package cn.npu.ride;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.ride.ApiError.require;

/** B 维护审核、禁止运营、车辆占用，A 接单和 C 出车/派单使用同一份资格事实。 */
@Service
public class DriverEligibilityService {
    private static final String SELECT =
        """
            SELECT u.id,u.username,u.approved,u.online,e.plate_no,e.vehicle_type,e.disabled,e.disabled_reason,
                   v.city_code,v.brand,v.model,v.color,v.archived,v.vehicle_type AS registered_type,
                   eco.service_type AS extra_economy, std.service_type AS extra_standard,
                   a.state,a.feedback,a.licence_expiry,a.identity_expiry,
                   a.registration_expiry,i.phone,i.registered_at,i.real_name,i.enabled,a.submitted_at,
                   EXISTS(SELECT 1 FROM ride_orders o WHERE o.driver_id=u.id AND o.status IN ('ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')) AS busy
            FROM ride_users u LEFT JOIN driver_eligibility e ON e.driver_id=u.id
            LEFT JOIN ride_vehicles v ON v.plate_no=e.plate_no
            LEFT JOIN driver_additional_services eco ON eco.driver_id=e.driver_id AND eco.service_type='ECONOMY'
                AND eco.plate_no=e.plate_no AND eco.vehicle_type=e.vehicle_type
            LEFT JOIN driver_additional_services std ON std.driver_id=e.driver_id AND std.service_type='STANDARD'
                AND std.plate_no=e.plate_no AND std.vehicle_type=e.vehicle_type
            LEFT JOIN driver_applications a ON a.driver_id=u.id
            LEFT JOIN ride_identity i ON i.user_id=u.id
            WHERE u.role='DRIVER'
            """;
    private static final RowMapper<Map<String, Object>> DRIVER = (row, index) -> {
        var data = new LinkedHashMap<String, Object>();
        data.put("id", row.getLong("id"));
        data.put("username", row.getString("username"));
        boolean approved = row.getBoolean("approved");
        boolean disabled = row.getBoolean("disabled") || Boolean.FALSE.equals(row.getObject("enabled", Boolean.class));
        String state = row.getString("state");
        boolean expired =
            "APPROVED".equals(state) && (!DriverDocuments.valid(row.getDate("identity_expiry").toLocalDate())
                || !DriverDocuments.valid(row.getDate("licence_expiry").toLocalDate())
                || !DriverDocuments.valid(row.getDate("registration_expiry").toLocalDate()));
        data.put("reviewState", expired ? "EXPIRED" : state != null ? state : approved ? "LEGACY" : "DRAFT");
        data.put("feedback", row.getString("feedback"));
        data.put("cityCode", row.getString("city_code"));
        data.put("brand", row.getString("brand"));
        data.put("model", row.getString("model"));
        data.put("color", row.getString("color"));
        data.put("registeredAt", row.getTimestamp("registered_at"));
        data.put("submittedAt", row.getTimestamp("submitted_at"));
        data.put("realName", row.getString("real_name"));
        data.put("phone", row.getString("phone"));
        data.put("busy", row.getBoolean("busy"));
        data.put("approved", approved);
        data.put("online", row.getBoolean("online"));
        data.put("disabled", disabled);
        data.put("disabledReason", row.getString("disabled_reason"));
        String plate = row.getString("plate_no");
        String type = row.getString("vehicle_type");
        data.put("plateNo", plate);
        data.put("vehicleType", type);
        var extra = new LinkedHashSet<String>();
        if (row.getString("extra_economy") != null) {
            extra.add("ECONOMY");
        }
        if (row.getString("extra_standard") != null) {
            extra.add("STANDARD");
        }
        extra.retainAll(allowedExtras(type));
        data.put("additionalServiceTypes", List.copyOf(extra));
        // 历史审核结果保留。左连接未匹配时 getBoolean 会把 NULL 当作 false，不能据此确认车辆有效。
        String problem = null;
        if (plate != null) {
            if (!validVehicle(plate, type)) {
                problem = "INVALID";
            } else if (row.getString("registered_type") == null) {
                problem = "MISSING";
            } else if (!Boolean.FALSE.equals(row.getObject("archived", Boolean.class))) {
                problem = "ARCHIVED";
            } else if (!type.equals(row.getString("registered_type"))) {
                problem = "TYPE_MISMATCH";
            }
        }
        data.put("vehicleProblem", problem);
        data.put("eligible", approved && !disabled && !expired && plate != null && problem == null);
        return data;
    };
    private final JdbcTemplate db;

    private final DriverDocuments documents;
    private final VehicleArchive vehicles;
    private final ObjectProvider<DriverPresence> presence;
    private final Inbox inbox;
    private final ServiceAreas areas;

    public DriverEligibilityService(JdbcTemplate db, DriverDocuments documents, VehicleArchive vehicles,
        ObjectProvider<DriverPresence> presence, Inbox inbox, ServiceAreas areas) {
        this.documents = documents;
        this.vehicles = vehicles;
        this.presence = presence;
        this.inbox = inbox;
        this.areas = areas;
        this.db = db;
    }

    public List<Map<String, Object>> drivers() {
        return db.query(SELECT + " ORDER BY u.id", DRIVER);
    }

    public VehicleArchive.Page<Map<String, Object>> page(String keyword, String review, String work,
        java.time.LocalDate from, java.time.LocalDate to, int page, int size) {
        int offset = VehicleArchive.offset(page, size);
        StringBuilder clause = new StringBuilder(" FROM (" + SELECT + ") d WHERE 1=1");
        var args = new java.util.ArrayList<Object>();
        if (!keyword.isBlank()) {
            clause.append(" AND (username LIKE ? OR real_name LIKE ? OR phone LIKE ? OR plate_no LIKE ?)");
            for (int i = 0; i < 4; i++) {
                args.add("%" + keyword.strip() + "%");
            }
        }
        if (!review.isEmpty()) {
            clause
                .append(
                    " AND CASE WHEN state='APPROVED' AND LEAST(identity_expiry,licence_expiry,registration_expiry)<?")
                .append(
                    " THEN 'EXPIRED' ELSE COALESCE(state,CASE WHEN approved=TRUE THEN 'LEGACY' ELSE 'DRAFT' END) END=?");
            args.add(java.time.LocalDate.now(DriverDocuments.SHANGHAI));
            args.add(review);
        }
        if (from != null) {
            clause.append(" AND registered_at>=?");
            args.add(from.atStartOfDay());
        }
        if (to != null) {
            clause.append(" AND registered_at<?");
            args.add(to.plusDays(1).atStartOfDay());
        }
        require(from == null || to == null || !to.isBefore(from), 400, "注册时间范围不正确");
        clause.append(switch (work) {
            case "" -> "";
            case "BUSY" -> " AND busy=TRUE";
            case "ONLINE" -> " AND online=TRUE AND busy=FALSE";
            case "OFFLINE" -> " AND online=FALSE AND busy=FALSE";
            case "DISABLED" -> " AND disabled=TRUE";
            default -> throw new ApiError.Failure(400, "运营状态不正确");
        });
        var rows = db.query("SELECT *" + clause + " ORDER BY id DESC LIMIT " + size + " OFFSET " + offset, DRIVER,
            args.toArray());
        return new VehicleArchive.Page<>(rows,
            db.queryForObject("SELECT COUNT(*)" + clause, Long.class, args.toArray()), page, size);
    }

    public Optional<Map<String, Object>> find(long driverId) {
        return db.query(SELECT + " AND u.id=?", DRIVER, driverId).stream().findFirst();
    }

    public Map<String, Object> detail(long driverId) {
        return find(driverId).orElseThrow(() -> new ApiError.Failure(404, "司机不存在"));
    }

    private static Set<String> allowedExtras(String type) {
        if ("PREMIUM".equals(type)) {
            return Set.of("ECONOMY", "STANDARD");
        }
        if ("STANDARD".equals(type)) {
            return Set.of("ECONOMY");
        }
        return Set.of();
    }

    public Set<String> serviceTypes(long driverId) {
        return serviceTypes(detail(driverId));
    }

    /** 保留真实车型作为车辆信息。可接服务档位只用于订单匹配，价格始终取乘客报价。 */
    public static Set<String> serviceTypes(Map<String, Object> driver) {
        if (!Boolean.TRUE.equals(driver.get("eligible"))) {
            return Set.of();
        }
        var result = new LinkedHashSet<String>();
        String type = (String)driver.get("vehicleType");
        result.add(type);
        if (driver.get("additionalServiceTypes") instanceof List<?> extra) {
            for (String allowed : allowedExtras(type)) {
                if (extra.contains(allowed)) {
                    result.add(allowed);
                }
            }
        }
        return Set.copyOf(result);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> setAdditionalServices(long id, String plate, String type, List<String> requested) {
        lockDriver(id);
        requireIdle(id);
        var driver = detail(id);
        require(Boolean.TRUE.equals(driver.get("eligible")), 403, "请先通过审核并绑定有效车辆");
        require(plate.equals(driver.get("plateNo")) && type.equals(driver.get("vehicleType")), 409, "绑定车辆已变化，请刷新后重新选择");
        var extras = new LinkedHashSet<>(requested);
        require(extras.size() == requested.size() && allowedExtras(type).containsAll(extras), 400, "只能勾选比绑定车辆低的服务档位");
        var current = (List<?>)driver.get("additionalServiceTypes");
        // 即使城市已停用，也允许司机撤销已有偏好。
        if (!current.containsAll(extras)) {
            String city = (String)driver.get("cityCode");
            db.queryForList("SELECT code FROM fare_cities WHERE code=? FOR UPDATE", city);
            var area = areas.one(city);
            require(area.open() && extras.stream().allMatch(t -> current.contains(t) || area.carTypes().contains(t)),
                409, "车辆所在城市尚未开通该服务，请刷新后重选");
        }
        clearAdditionalServices(id);
        for (String extra : extras) {
            db.update(
                "INSERT INTO driver_additional_services(driver_id,plate_no,vehicle_type,service_type) VALUES (?,?,?,?)",
                id, plate, type, extra);
        }
        return detail(id);
    }

    private void clearAdditionalServices(long id) {
        db.update("DELETE FROM driver_additional_services WHERE driver_id=?", id);
    }

    public void requireEligible(long driverId) {
        requireEligible(driverId, null);
    }

    public void requireEligible(long driverId, String vehicleType) {
        requireEligible(driverId, vehicleType, null);
    }

    public void requireEligible(long driverId, String vehicleType, String cityCode) {
        var driver = detail(driverId);
        require(!"EXPIRED".equals(driver.get("reviewState")), 403, "司机证件已过期");
        require(cityCode == null || driver.get("cityCode") == null || cityCode.equals(driver.get("cityCode")), 403,
            "车辆不在此城市运营");
        require(!Boolean.TRUE.equals(driver.get("disabled")), 403, "该司机已被禁止运营");
        require(Boolean.TRUE.equals(driver.get("approved")), 403, "司机尚未审核通过");
        require(!"MISSING".equals(driver.get("vehicleProblem")), 403, "请联系管理员补建车辆档案");
        require(Boolean.TRUE.equals(driver.get("eligible")), 403, "请先由管理员绑定有效车辆");
        require(vehicleType == null || serviceTypes(driver).contains(vehicleType), 403, "司机未开通该订单的服务档位");
        if (cityCode != null && vehicleType != null) {
            var city = areas.one(cityCode);
            require(city.open() && city.carTypes().contains(vehicleType), 403, "运营城市已停用该服务");
        }
    }

    @Transactional
    Map<String, Object> approveAndBind(long driverId, String plateNo, String vehicleType) {
        return approveAndBind(driverId, plateNo, vehicleType, null, null, DriverDocuments.legacyApplication(driverId));
    }

    @Transactional
    public Map<String, Object> approveAndBind(long driverId, String plateNo, String vehicleType, Long reviewer,
        String feedback, String applicationId) {
        lockDriver(driverId);
        if (plateNo != null || vehicleType != null) {
            require(validVehicle(plateNo, vehicleType), 400, "请输入有效车牌和车型");
        }
        documents.review(driverId, reviewer, true, feedback, applicationId);
        if (plateNo != null) {
            require(!db.queryForList(
                "SELECT driver_id FROM driver_applications WHERE driver_id=? AND plate_no=? AND vehicle_type=?",
                driverId, plateNo, vehicleType).isEmpty(), 409, "绑定车辆必须与本次审核资料一致");
            saveVehicle(driverId, plateNo, vehicleType, reviewer);
        } else {
            clearAdditionalServices(driverId);
            db.update("UPDATE driver_eligibility SET plate_no=NULL,vehicle_type=NULL WHERE driver_id=?", driverId);
        }
        return detail(driverId);
    }

    @Transactional
    public Map<String, Object> reject(long driverId, long reviewer, String feedback, String applicationId) {
        lockDriver(driverId);
        documents.review(driverId, reviewer, false, feedback, applicationId);
        return detail(driverId);
    }

    @Transactional
    public Map<String, Object> bind(long driverId, String plateNo, String vehicleType, long reviewer) {
        lockDriver(driverId);
        require(Boolean.TRUE.equals(detail(driverId).get("approved")), 409, "司机尚未审核通过");
        saveVehicle(driverId, plateNo, vehicleType, reviewer);
        return detail(driverId);
    }

    @Transactional
    public Map<String, Object> unbind(long driverId, long reviewer) {
        lockDriver(driverId);
        requireIdle(driverId);
        String old = (String)detail(driverId).get("plateNo");
        if (old != null) {
            vehicles.log(old, reviewer, "UNBIND", "解绑司机 #" + driverId);
            inbox.send(driverId, "车辆档案", "车辆 " + old + " 已解绑", null);
        }
        clearAdditionalServices(driverId);
        db.update("""
            UPDATE driver_eligibility SET plate_no=NULL,vehicle_type=NULL,updated_at=CURRENT_TIMESTAMP
            WHERE driver_id=?
            """, driverId);
        return detail(driverId);
    }

    @Transactional
    public Map<String, Object> setDisabled(long driverId, boolean disabled, String reason) {
        lockDriver(driverId);
        if (disabled) {
            presence.getObject().disconnect(driverId);
        }
        String note = !disabled || reason == null || reason.isBlank() ? null : reason.strip();
        require(note == null || note.length() <= 120, 400, "禁止原因不能超过120字");
        inbox.send(driverId, "运营资格", disabled ? "已暂停运营" + (note == null ? "" : "，" + note) : "已恢复运营资格", null);
        ensureRecord(driverId);
        db.update("""
            UPDATE driver_eligibility SET disabled=?,disabled_reason=?,updated_at=CURRENT_TIMESTAMP
            WHERE driver_id=?
            """, disabled, note, driverId);
        return detail(driverId);
    }

    public record MissingVehicle(String plateNo, String vehicleType) {
    }

    public MissingVehicle missingVehicle(long id) {
        var driver = detail(id);
        require("MISSING".equals(driver.get("vehicleProblem")), 409, "车辆绑定或档案已变化，请刷新司机列表");
        return new MissingVehicle((String)driver.get("plateNo"), (String)driver.get("vehicleType"));
    }

    @Transactional
    public VehicleArchive.Vehicle restoreVehicle(long id, VehicleArchive.Vehicle vehicle, long actor) {
        lockDriver(id);
        var binding = missingVehicle(id);
        require(binding.plateNo().equals(vehicle.plateNo()) && binding.vehicleType().equals(vehicle.vehicleType()), 409,
            "车牌或类型与当前绑定不符，请重新核对");
        return vehicles.save(actor, vehicle, false);
    }

    private static boolean validVehicle(String plate, String type) {
        return plate != null && VehicleArchive.PLATE.matcher(plate).matches() && type != null
            && VehicleTypes.ALL.containsKey(type);
    }

    private void saveVehicle(long id, String plateNo, String vehicleType, Long reviewer) {
        String plate = plateNo == null ? "" : plateNo.strip().toUpperCase(Locale.ROOT);
        String type = vehicleType == null ? "" : vehicleType.strip().toUpperCase(Locale.ROOT);
        require(VehicleArchive.PLATE.matcher(plate).matches(), 400, "请输入有效车牌，例如陕A12345");
        require(VehicleTypes.ALL.containsKey(type), 400, "请选择有效的车辆类型");
        var driver = detail(id);
        boolean sameBinding = plate.equals(driver.get("plateNo")) && type.equals(driver.get("vehicleType"));
        if (!sameBinding) {
            requireIdle(id);
        }
        var vehicle = vehicles.findForUpdate(plate);
        require(vehicle != null && vehicle.vehicleType().equals(type), 409, "请先核对现有车辆档案和车型");
        vehicles.validateCity(vehicle);
        if (sameBinding) {
            return;
        }
        clearAdditionalServices(id);
        if (driver.get("plateNo") != null) {
            vehicles.log((String)driver.get("plateNo"), reviewer, "UNBIND", "换车解绑司机 #" + id);
        }
        ensureRecord(id);
        try {
            db.update("""
                UPDATE driver_eligibility SET plate_no=?,vehicle_type=?,updated_at=CURRENT_TIMESTAMP
                WHERE driver_id=?
                """, plate, type, id);
            vehicles.log(plate, reviewer, "BIND", "绑定司机 #" + id);
            inbox.send(id, "车辆档案", "车辆 " + plate + " 已绑定，请核对运营城市", null);
        } catch (DuplicateKeyException conflict) {
            throw new ApiError.Failure(409, "该车牌已被其他司机绑定，请先解绑");
        }
    }

    // 审核、绑定、禁止运营、司机出车及接单都先锁同一用户行。
    private void lockDriver(long id) {
        require(!db.queryForList("SELECT id FROM ride_users WHERE id=? AND role='DRIVER' FOR UPDATE", id).isEmpty(),
            404, "司机不存在");
    }

    private void ensureRecord(long id) {
        if (db.queryForList("SELECT driver_id FROM driver_eligibility WHERE driver_id=?", id).isEmpty()) {
            db.update("INSERT INTO driver_eligibility(driver_id) VALUES (?)", id);
        }
    }

    private void requireIdle(long id) {
        require(!Boolean.TRUE.equals(detail(id).get("online")), 409, "请司机先收车，再调整车辆或运营资格");
        require(db.queryForList("""
            SELECT driver_id FROM t_driver_work_status WHERE driver_id=?
              AND (work_status<>'OFFLINE' OR current_order_id IS NOT NULL)
            """, Long.toString(id)).isEmpty(), 409, "司机正在运营，请先收车");
        require(db.queryForList("""
            SELECT id FROM ride_orders WHERE driver_id=?
              AND status IN ('ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')
            """, id).isEmpty(), 409, "司机有进行中的行程，暂时不能调整车辆或运营资格");
    }
}
