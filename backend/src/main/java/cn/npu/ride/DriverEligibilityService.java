package cn.npu.ride;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static cn.npu.ride.ApiError.require;

/** B 维护审核、禁止运营、车辆占用，A 接单和 C 出车/派单使用同一份资格事实。 */
@Service
public class DriverEligibilityService {
    private static final Pattern PLATE = Pattern.compile(
            "[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼][A-HJ-NP-Z][A-HJ-NP-Z0-9]{5,6}");
    private static final Set<String> VEHICLE_TYPES = Set.of("ECONOMY", "STANDARD", "PREMIUM");
    private static final String SELECT = """
            SELECT u.id,u.username,u.approved,u.online,e.plate_no,e.vehicle_type,e.disabled,e.disabled_reason
            FROM ride_users u LEFT JOIN driver_eligibility e ON e.driver_id=u.id
            WHERE u.role='DRIVER'
            """;
    private static final RowMapper<Map<String, Object>> DRIVER = (row, index) -> {
        var data = new LinkedHashMap<String, Object>();
        data.put("id", row.getLong("id"));
        data.put("username", row.getString("username"));
        boolean approved = row.getBoolean("approved");
        boolean disabled = row.getBoolean("disabled");
        data.put("approved", approved);
        data.put("online", row.getBoolean("online"));
        data.put("disabled", disabled);
        data.put("disabledReason", row.getString("disabled_reason"));
        String plate = row.getString("plate_no");
        String type = row.getString("vehicle_type");
        data.put("plateNo", plate);
        data.put("vehicleType", type);
        data.put("eligible", approved && !disabled && validVehicle(plate, type));
        return data;
    };
    private final JdbcTemplate db;

    public DriverEligibilityService(JdbcTemplate db) {
        this.db = db;
    }

    public List<Map<String, Object>> drivers() {
        return db.query(SELECT + " ORDER BY u.id", DRIVER);
    }

    public Optional<Map<String, Object>> find(long driverId) {
        return db.query(SELECT + " AND u.id=?", DRIVER, driverId).stream().findFirst();
    }

    public Map<String, Object> detail(long driverId) {
        return find(driverId).orElseThrow(() -> new ApiError.Failure(404, "司机不存在"));
    }

    public void requireEligible(long driverId) {
        requireEligible(driverId, null);
    }

    public void requireEligible(long driverId, String vehicleType) {
        var driver = detail(driverId);
        require(!Boolean.TRUE.equals(driver.get("disabled")), 403, "该司机已被禁止运营");
        require(Boolean.TRUE.equals(driver.get("approved")), 403, "司机尚未审核通过");
        require(Boolean.TRUE.equals(driver.get("eligible")), 403, "请先由管理员绑定有效车辆");
        require(vehicleType == null || vehicleType.equals(driver.get("vehicleType")), 403, "车辆类型与订单要求不符");
    }

    @Transactional
    public Map<String, Object> approveAndBind(long driverId, String plateNo, String vehicleType) {
        lockDriver(driverId);
        db.update("UPDATE ride_users SET approved=TRUE WHERE id=?", driverId);
        if (plateNo != null || vehicleType != null) {
            saveVehicle(driverId, plateNo, vehicleType);
        }
        return detail(driverId);
    }

    @Transactional
    public Map<String, Object> bind(long driverId, String plateNo, String vehicleType) {
        lockDriver(driverId);
        require(Boolean.TRUE.equals(detail(driverId).get("approved")), 409, "司机尚未审核通过");
        saveVehicle(driverId, plateNo, vehicleType);
        return detail(driverId);
    }

    @Transactional
    public Map<String, Object> unbind(long driverId) {
        lockDriver(driverId);
        requireIdle(driverId);
        db.update("""
                UPDATE driver_eligibility SET plate_no=NULL,vehicle_type=NULL,updated_at=CURRENT_TIMESTAMP
                WHERE driver_id=?
                """, driverId);
        return detail(driverId);
    }

    @Transactional
    public Map<String, Object> setDisabled(long driverId, boolean disabled, String reason) {
        lockDriver(driverId);
        if (disabled) requireIdle(driverId);
        String note = !disabled || reason == null || reason.isBlank() ? null : reason.strip();
        require(note == null || note.length() <= 120, 400, "禁止原因不能超过120字");
        ensureRecord(driverId);
        db.update("""
                UPDATE driver_eligibility SET disabled=?,disabled_reason=?,updated_at=CURRENT_TIMESTAMP
                WHERE driver_id=?
                """, disabled, note, driverId);
        return detail(driverId);
    }

    private static boolean validVehicle(String plate, String type) {
        return plate != null && PLATE.matcher(plate).matches() && type != null && VEHICLE_TYPES.contains(type);
    }

    private void saveVehicle(long id, String plateNo, String vehicleType) {
        String plate = plateNo == null ? "" : plateNo.strip().toUpperCase(Locale.ROOT);
        String type = vehicleType == null ? "" : vehicleType.strip().toUpperCase(Locale.ROOT);
        require(PLATE.matcher(plate).matches(), 400, "请输入有效的模拟车牌，例如陕A12345");
        require(VEHICLE_TYPES.contains(type), 400, "请选择有效的车辆类型");
        var driver = detail(id);
        if (plate.equals(driver.get("plateNo")) && type.equals(driver.get("vehicleType"))) return;
        requireIdle(id);
        ensureRecord(id);
        try {
            db.update("""
                    UPDATE driver_eligibility SET plate_no=?,vehicle_type=?,updated_at=CURRENT_TIMESTAMP
                    WHERE driver_id=?
                    """, plate, type, id);
        } catch (DuplicateKeyException conflict) {
            throw new ApiError.Failure(409, "该车牌已被其他司机绑定，请先解绑");
        }
    }

    // 审核、绑定、禁止运营、司机出车及接单都先锁同一用户行。
    private void lockDriver(long id) {
        require(!db.queryForList("SELECT id FROM ride_users WHERE id=? AND role='DRIVER' FOR UPDATE", id)
                .isEmpty(), 404, "司机不存在");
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
