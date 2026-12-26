package cn.npu.ride;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.VehicleArchive.Vehicle;

@Service
public class DriverDocuments {
    public record Form(String realName, String identityNumber, String licenceNumber, String registrationNumber,
        LocalDate identityExpiry, LocalDate licenceExpiry, LocalDate registrationExpiry, Vehicle vehicle,
        Map<String, String> photos) {
    }

    private final JdbcTemplate db;
    private final IdentityImages images;
    private final VehicleArchive vehicles;
    private final Inbox inbox;
    static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    public DriverDocuments(JdbcTemplate db, IdentityImages images, VehicleArchive vehicles, Inbox inbox) {
        this.db = db;
        this.images = images;
        this.vehicles = vehicles;
        this.inbox = inbox;
    }

    private byte[] encrypt(long id, String purpose, String number) {
        return images.encrypt(id, purpose, number.getBytes(StandardCharsets.UTF_8));
    }

    private String decrypt(long id, String purpose, byte[] data) {
        return new String(images.decrypt(id, purpose, data), StandardCharsets.UTF_8);
    }

    static boolean valid(LocalDate date) {
        return date != null && !date.isBefore(LocalDate.now(SHANGHAI));
    }

    // 升级前每个司机最多有一份当前申请。无需重写旧库，重提后始终改用独立 UUID。
    static String legacyApplication(long driverId) {
        return "legacy-" + driverId;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> read(long id) {
        var rows = db.query("SELECT * FROM driver_applications WHERE driver_id=?", (r, n) -> {
            Map<String, Object> answer = new LinkedHashMap<>();
            String applicationId = r.getString("application_id");
            answer.put("applicationId", applicationId == null ? legacyApplication(id) : applicationId);
            answer.put("state", r.getString("state"));
            answer.put("realName", r.getString("real_name"));
            answer.put("identityNumber", decrypt(id, "identity", r.getBytes("identity_number")));
            answer.put("licenceNumber", decrypt(id, "licence", r.getBytes("licence_number")));
            answer.put("registrationNumber", decrypt(id, "registration", r.getBytes("registration_number")));
            answer.put("identityExpiry", r.getString("identity_expiry"));
            answer.put("licenceExpiry", r.getString("licence_expiry"));
            answer.put("registrationExpiry", r.getString("registration_expiry"));
            answer.put("feedback", r.getString("feedback"));
            answer.put("submittedAt", r.getTimestamp("submitted_at"));
            answer.put("reviewedAt", r.getTimestamp("reviewed_at"));
            answer.put("vehicle", new Vehicle(r.getString("plate_no"), r.getString("vehicle_type"),
                r.getString("city_code"), r.getString("brand"), r.getString("model"), r.getString("color")));
            return answer;
        }, id);
        if (rows.isEmpty()) {
            return Map.of("state",
                Boolean.TRUE.equals(db.queryForObject("SELECT approved FROM ride_users WHERE id=?", Boolean.class, id))
                    ? "LEGACY" : "DRAFT");
        }
        Map<String, Object> answer = rows.getFirst();
        Map<String, String> photos = new LinkedHashMap<>();
        db.query("SELECT id,purpose FROM ride_images WHERE owner_id=? AND purpose<>'avatar'",
            (org.springframework.jdbc.core.RowCallbackHandler)r -> photos.put(r.getString(2), r.getString(1)), id);
        answer.put("photos", photos);
        answer.put("reviews", db.queryForList(
            "SELECT state,feedback,created_at FROM driver_reviews WHERE driver_id=? ORDER BY id DESC", id));
        return answer;
    }

    @Transactional
    public Object submit(long id, Form form) {
        IdentityController.ensure(db, id);
        String name = Vehicle.clean(form.realName(), 40, "真实姓名");
        require(name.matches("[\\p{L}· .'-]{2,40}") && name.matches(".*\\p{L}.*"), 400, "姓名格式有误");
        require(form.identityNumber() != null && form.identityNumber().matches("[0-9]{17}[0-9Xx]"), 400,
            "请核对 18 位身份证号");
        require(form.licenceNumber() != null && form.licenceNumber().matches("[A-Za-z0-9-]{6,32}"), 400, "请核对驾驶证号");
        require(form.registrationNumber() != null && form.registrationNumber().matches("[\\p{L}0-9-]{5,32}"), 400,
            "请核对行驶证号");
        require(valid(form.identityExpiry()) && valid(form.licenceExpiry()) && valid(form.registrationExpiry()), 400,
            "证件有效期不能为空或已过期");
        Vehicle v = form.vehicle();
        require(v != null, 400, "请填写车辆档案");
        require(form.photos() != null && form.photos().size() == 6
            && form.photos().keySet().containsAll(IdentityImages.PAGES), 400, "请提供六张证件照片");
        require(db.queryForList("SELECT driver_id FROM driver_applications WHERE driver_id=? AND state='PENDING'", id)
            .isEmpty(), 409, "资料正在审核，不能重复提交");
        require(
            db.queryForList("SELECT id FROM ride_users WHERE id=? AND online=TRUE", id).isEmpty() && db.queryForList(
                "SELECT id FROM ride_orders WHERE driver_id=? AND status IN ('ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')",
                id).isEmpty(),
            409, "请结束行程并收车后再更新证件");
        vehicles.validateCity(v);
        for (String purpose : IdentityImages.PAGES) {
            images.save(id, purpose, form.photos().get(purpose));
        }
        db.update("DELETE FROM driver_applications WHERE driver_id=?", id);
        db.update(
            """
                INSERT INTO driver_applications(application_id,driver_id,real_name,identity_number,licence_number,registration_number,
                  identity_expiry,licence_expiry,registration_expiry,plate_no,vehicle_type,city_code,brand,model,color,state)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'PENDING')
                """,
            UUID.randomUUID().toString(), id, name, encrypt(id, "identity", form.identityNumber()),
            encrypt(id, "licence", form.licenceNumber()), encrypt(id, "registration", form.registrationNumber()),
            form.identityExpiry(), form.licenceExpiry(), form.registrationExpiry(), v.plateNo(), v.vehicleType(),
            v.cityCode(), v.brand(), v.model(), v.color());
        db.update("UPDATE ride_users SET approved=FALSE WHERE id=?", id);
        inbox.admins("资质审核", "司机 #" + id + " 已提交证件，请核对照片、车辆和有效期", null);
        return Map.of("state", "PENDING");
    }

    void review(long id, Long reviewer, boolean approve, String feedback, String applicationId) {
        String note = feedback == null ? "" : feedback.strip();
        require(note.length() <= 240 && (approve || !note.isEmpty()), 400, "驳回时须填写原因，审核意见最多 240 字");
        String state = approve ? "APPROVED" : "REJECTED";
        require(applicationId != null && !applicationId.isBlank(), 409, "请刷新页面，重新查看本次申请后再审核");
        int changed = db.update("""
            UPDATE driver_applications SET state=?,reviewer=?,feedback=?,reviewed_at=CURRENT_TIMESTAMP
            WHERE driver_id=? AND state='PENDING' AND COALESCE(application_id,?)=?
            """, state, reviewer, note, id, legacyApplication(id), applicationId);
        require(changed == 1, 409, "申请已变更或已处理，请关闭窗口并重新查看最新资料");
        if (approve) {
            require(db.queryForList("SELECT purpose FROM ride_images WHERE owner_id=?", String.class, id)
                .containsAll(IdentityImages.PAGES), 409, "证件照片不完整，请驳回后重新提交");
            var application = db.queryForMap("SELECT * FROM driver_applications WHERE driver_id=?", id);
            for (String col : new String[] {"identity_expiry", "licence_expiry", "registration_expiry"}) {
                require(valid(((java.sql.Date)application.get(col)).toLocalDate()), 409, "证件已过期，请驳回后重新提交");
            }
            var vehicle = new Vehicle((String)application.get("plate_no"), (String)application.get("vehicle_type"),
                (String)application.get("city_code"), (String)application.get("brand"),
                (String)application.get("model"), (String)application.get("color"));
            vehicles.validateCity(vehicle);
            var existing = vehicles.findForUpdate(vehicle.plateNo());
            if (existing == null) {
                vehicles.save(reviewer == null ? id : reviewer, vehicle, false);
            } else {
                require(existing.equals(vehicle), 409, "车辆档案与提交资料不一致，请先核对");
            }
            db.update("UPDATE ride_identity SET real_name=? WHERE user_id=?", application.get("real_name"), id);
        }
        db.update("UPDATE ride_users SET approved=? WHERE id=?", approve, id);
        db.update("INSERT INTO driver_reviews(driver_id,reviewer,state,feedback) VALUES (?,?,?,?)", id, reviewer, state,
            note);
        inbox.send(id, "资质审核", (approve ? "审核已通过" : "审核已驳回") + (note.isEmpty() ? "" : "，" + note), null);
    }
}
