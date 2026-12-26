package cn.npu.ride;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.ride.ApiError.require;

/** 一份服务范围供开城、地图、报价和派单共用。旧库仅对原有运营城市保留中心点。 */
@Service
public class ServiceAreas {
    private final JdbcTemplate db;

    public ServiceAreas(JdbcTemplate db) {
        this.db = db;
    }

    public record Area(String code, String name, boolean enabled, Double lng, Double lat, int radius, boolean archived,
        List<String> carTypes) {
        public boolean ready() {
            return lng != null && !carTypes.isEmpty() && !archived;
        }

        public boolean open() {
            return enabled && ready();
        }
    }

    private static double[] legacy(String code, String name) {
        if ("XIAN".equals(code) || "610100".equals(code) || name.startsWith("西安")) {
            return new double[] {108.940174, 34.341568};
        }
        if ("110100".equals(code) || name.startsWith("北京")) {
            return new double[] {116.397428, 39.90923};
        }
        if ("310100".equals(code) || name.startsWith("上海")) {
            return new double[] {121.473701, 31.230416};
        }
        if ("330100".equals(code) || name.startsWith("杭州")) {
            return new double[] {120.15507, 30.274084};
        }
        if ("440300".equals(code) || name.startsWith("深圳")) {
            return new double[] {114.057868, 22.543099};
        }
        return null;
    }

    public List<Area> all() {
        return query(null);
    }

    public Optional<Area> find(String code) {
        return code == null ? Optional.empty() : query(code).stream().findFirst();
    }

    public Area one(String code) {
        return find(code).orElseThrow(() -> new ApiError.Failure(404, "城市不存在"));
    }

    /** 调用方已取得城市行锁。当前读避免 MySQL 事务快照遗漏刚刚提交的停用操作。 */
    public void requireActiveType(String city, String type) {
        require(VehicleTypes.ALL.containsKey(type), 400, "不支持该服务类型");
        require(db.queryForList("""
            SELECT vehicle_type FROM fare_paused_services WHERE city_code=? AND vehicle_type=? FOR UPDATE
            """, city, type).isEmpty(), 409, VehicleTypes.ALL.get(type) + "服务已停用，请重新选择车型");
    }

    private List<Area> query(String code) {
        Object[] args = code == null ? new Object[] {} : new Object[] {code};
        Map<String, List<String>> types = new HashMap<>();
        db.query("""
            SELECT DISTINCT r.city_code, r.vehicle_type FROM fare_rules r
            LEFT JOIN fare_paused_services p ON p.city_code=r.city_code AND p.vehicle_type=r.vehicle_type
            WHERE p.city_code IS NULL
            """ + (code == null ? "" : " AND r.city_code=?"),
            (org.springframework.jdbc.core.RowCallbackHandler)rs -> types
                .computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2)),
            args);
        return db.query("""
            SELECT c.code,c.name,c.enabled,a.lng,a.lat,a.radius_m,a.archived
            FROM fare_cities c LEFT JOIN fare_areas a ON a.city_code=c.code
            """ + (code == null ? " ORDER BY c.code" : " WHERE c.code=?"), (rs, i) -> {
            var key = rs.getString(1);
            var name = rs.getString(2);
            boolean stored = rs.getObject(4) != null;
            var center = stored ? new double[] {rs.getDouble(4), rs.getDouble(5)} : legacy(key, name);
            return new Area(key, name, rs.getBoolean(3), center == null ? null : center[0],
                center == null ? null : center[1], stored ? rs.getInt(6) : 50000, rs.getBoolean(7),
                VehicleTypes.supported(types.getOrDefault(key, List.of())));
        }, args);
    }

    @Transactional
    public Area save(String code, String name, boolean enable, Double lng, Double lat, Integer radius,
        boolean archive) {
        return save(code, name, enable, lng, lat, radius, archive, false);
    }

    @Transactional
    public Area createDraft(String code, String name, Double lng, Double lat, Integer radius) {
        return save(code, name, false, lng, lat, radius, false, true);
    }

    private Area save(String code, String name, boolean enable, Double lng, Double lat, Integer radius, boolean archive,
        boolean createOnly) {
        name = name.strip();
        var old = db.queryForList("SELECT name FROM fare_cities WHERE code=? FOR UPDATE", String.class, code);
        boolean existing = !old.isEmpty();
        require(!createOnly || !existing, 409, "城市编码已存在，请在原城市修改价格");
        require(!archive || existing, 404, "没有可归档的城市");
        require(!archive || !enable, 400, "请先停用城市");
        Area prior = existing ? one(code) : null;
        if (lng == null && lat == null && prior != null) {
            lng = prior.lng();
            lat = prior.lat();
        }
        if (radius == null) {
            radius = prior == null ? 50000 : prior.radius();
        }
        require(lng != null && lat != null && lng >= 73 && lng <= 136 && lat >= 3 && lat <= 54 && radius >= 1000
            && radius <= 200000, 400, "请填写有效的城市中心经纬度和 1 至 200 公里服务半径");
        if (enable) {
            require(existing && !prior.carTypes().isEmpty(), 409, "请先保存为待开通城市并发布有效车型价格");
        }
        if (existing) {
            boolean rename = !name.equals(prior.name());
            if (rename || !enable || !lng.equals(prior.lng()) || !lat.equals(prior.lat()) || radius != prior.radius()) {
                require(db.queryForObject("""
                    SELECT COUNT(*) FROM ride_orders WHERE city=? AND status NOT IN ('PAID','CANCELLED')
                    """, Integer.class, prior.name()) == 0, 409, "存在未结订单，暂不能调整运营范围或停用");
                require(db.queryForObject("""
                    SELECT COUNT(*) FROM t_driver_work_status WHERE work_status IN ('ONLINE','BUSY')
                    AND LOCATE(?,operating_city_codes)>0
                    """, Integer.class, "\"" + code + "\"") == 0, 409, "请先让该市司机收车");
            }
            if (archive) {
                require(db.queryForObject("SELECT COUNT(*) FROM ride_vehicles WHERE city_code=? AND archived=FALSE",
                    Integer.class, code) == 0, 409, "仍有关联车辆，不能归档城市");
            }
        }
        try {
            if (existing) {
                db.update("UPDATE fare_cities SET name=?,enabled=? WHERE code=?", name, enable, code);
            } else {
                db.update("INSERT INTO fare_cities(code,name,enabled) VALUES (?,?,?)", code, name, enable);
            }
            if (db.update("UPDATE fare_areas SET lng=?,lat=?,radius_m=?,archived=? WHERE city_code=?", lng, lat, radius,
                archive, code) == 0) {
                db.update("INSERT INTO fare_areas(city_code,lng,lat,radius_m,archived) VALUES (?,?,?,?,?)", code, lng,
                    lat, radius, archive);
            }
        } catch (DuplicateKeyException e) {
            throw new ApiError.Failure(409, "城市名称或编码已存在");
        }
        return one(code);
    }
}
