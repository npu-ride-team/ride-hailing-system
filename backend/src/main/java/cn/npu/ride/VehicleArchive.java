package cn.npu.ride;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.ride.ApiError.require;

@Service
public class VehicleArchive {
    static final Pattern PLATE = Pattern.compile("[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼][A-HJ-NP-Z][A-HJ-NP-Z0-9]{5,6}");

    public record Vehicle(String plateNo, String vehicleType, String cityCode, String brand, String model,
        String color) {
        static String clean(String value, int max, String label) {
            require(value != null && !value.isBlank() && value.length() <= max
                && value.codePoints().noneMatch(Character::isISOControl), 400, "请核对" + label);
            return value.strip();
        }

        public Vehicle {
            plateNo = clean(plateNo, 10, "车牌号").toUpperCase(Locale.ROOT);
            require(PLATE.matcher(plateNo).matches(), 400, "请输入有效车牌，如陕A12345");
            vehicleType = clean(vehicleType, 20, "车辆类型").toUpperCase(Locale.ROOT);
            require(VehicleTypes.ALL.containsKey(vehicleType), 400, "车辆类型不可用");
            cityCode = clean(cityCode, 20, "运营城市").toUpperCase(Locale.ROOT);
            brand = clean(brand, 40, "车辆品牌");
            model = clean(model, 60, "型号");
            color = clean(color, 30, "车身颜色");
        }

        String description() {
            return String.join("　", cityCode, vehicleType, brand, model, color);
        }
    }

    public record Row(Vehicle vehicle, Long driverId, String username) {
    }

    public record Page<T>(List<T> items, long total, int page, int size) {
    }

    private final JdbcTemplate db;

    public VehicleArchive(JdbcTemplate db) {
        this.db = db;
    }

    static int offset(int page, int size) {
        require(page > 0 && page <= 1000000 && size > 0 && size <= 100, 400, "分页参数不正确");
        return (page - 1) * size;
    }

    Page<Row> list(String keyword, String city, String type, String binding, int page, int size) {
        String from = """
            FROM ride_vehicles v LEFT JOIN driver_eligibility e ON e.plate_no=v.plate_no
            LEFT JOIN ride_users u ON u.id=e.driver_id
            WHERE v.archived=FALSE AND (?='' OR v.city_code=?) AND (?='' OR v.vehicle_type=?)
              AND (?='' OR (?='FREE' AND e.driver_id IS NULL) OR (?='BOUND' AND e.driver_id IS NOT NULL))
              AND (?='' OR v.plate_no LIKE ? OR v.brand LIKE ? OR v.model LIKE ? OR u.username LIKE ?)
            """;
        String query = "%" + keyword.strip() + "%";
        Object[] args = {city, city, type, type, binding, binding, binding, keyword, query, query, query, query};
        int offset = offset(page, size);
        var items = db.query(
            "SELECT v.*,e.driver_id,u.username " + from + " ORDER BY v.updated_at DESC,v.plate_no LIMIT " + size
                + " OFFSET " + offset,
            (r, n) -> new Row(
                new Vehicle(r.getString("plate_no"), r.getString("vehicle_type"), r.getString("city_code"),
                    r.getString("brand"), r.getString("model"), r.getString("color")),
                r.getObject("driver_id", Long.class), r.getString("username")),
            args);
        return new Page<>(items, db.queryForObject("SELECT COUNT(*) " + from, Long.class, args), page, size);
    }

    void validateCity(Vehicle v) {
        require(!db.queryForList("SELECT code FROM fare_cities WHERE code=? AND enabled=TRUE FOR UPDATE", v.cityCode())
            .isEmpty(), 409, "运营城市未开通");
    }

    Vehicle findForUpdate(String plate) {
        return db
            .query("SELECT * FROM ride_vehicles WHERE plate_no=? AND archived=FALSE FOR UPDATE",
                (r, n) -> new Vehicle(r.getString("plate_no"), r.getString("vehicle_type"), r.getString("city_code"),
                    r.getString("brand"), r.getString("model"), r.getString("color")),
                plate)
            .stream().findFirst().orElse(null);
    }

    void log(String plate, Long actor, String action, String details) {
        db.update("INSERT INTO ride_vehicle_changes(plate_no,actor_id,action_type,details) VALUES (?,?,?,?)", plate,
            actor, action, details);
    }

    private void requireAvailable(String plate) {
        require(db.queryForList("SELECT driver_id FROM driver_eligibility WHERE plate_no=?", plate).isEmpty(), 409,
            "请先解除司机绑定");
        require(db.queryForList("""
            SELECT p.order_id FROM ride_parties p JOIN ride_orders o ON o.id=p.order_id
            WHERE p.plate_no=? AND p.party='DRIVER' AND o.status NOT IN ('PAID','CANCELLED','REFUNDED')
            """, plate).isEmpty(), 409, "该车辆关联未结束订单");
    }

    @Transactional
    public Vehicle save(long actor, Vehicle v, boolean edit) {
        validateCity(v);
        var old = findForUpdate(v.plateNo());
        if (edit) {
            require(old != null, 404, "车辆不存在");
            requireAvailable(v.plateNo());
            db.update(
                "UPDATE ride_vehicles SET vehicle_type=?,city_code=?,brand=?,model=?,color=?,updated_at=CURRENT_TIMESTAMP WHERE plate_no=?",
                v.vehicleType(), v.cityCode(), v.brand(), v.model(), v.color(), v.plateNo());
        } else {
            require(old == null, 409, "车牌已存在");
            try {
                db.update("""
                    INSERT INTO ride_vehicles(plate_no,vehicle_type,city_code,brand,model,color) VALUES (?,?,?,?,?,?)
                    """, v.plateNo(), v.vehicleType(), v.cityCode(), v.brand(), v.model(), v.color());
            } catch (DuplicateKeyException ex) {
                throw new ApiError.Failure(409, "车牌已存在或已归档");
            }
        }
        log(v.plateNo(), actor, edit ? "EDIT" : "CREATE",
            (old == null ? "" : old.description() + " → ") + v.description());
        return v;
    }

    @Transactional
    public void delete(long actor, String plate, String confirm) {
        require(plate.equals(confirm), 400, "请确认要删除的车牌");
        var vehicle = findForUpdate(plate);
        require(vehicle != null, 404, "车辆不存在");
        requireAvailable(plate);
        db.update("UPDATE ride_vehicles SET archived=TRUE,updated_at=CURRENT_TIMESTAMP WHERE plate_no=?", plate);
        log(plate, actor, "ARCHIVE", vehicle.description());
    }
}
