package cn.npu.ride;

import java.time.LocalDate;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api")
public class DirectoryController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final DriverEligibilityService drivers;
    private final VehicleArchive vehicles;
    private final DriverDocuments documents;

    public DirectoryController(JdbcTemplate db, AuthService auth, DriverEligibilityService drivers,
        VehicleArchive vehicles, DriverDocuments documents) {
        this.db = db;
        this.auth = auth;
        this.drivers = drivers;
        this.vehicles = vehicles;
        this.documents = documents;
    }

    private long user(String bearer, String role) {
        var user = auth.user(bearer);
        role(user, role);
        return user.id();
    }

    @GetMapping("/identity/options")
    public Object options(@RequestHeader(value = "Authorization", required = false) String bearer) {
        auth.user(bearer);
        return Map.of("types", VehicleTypes.ALL, "cities",
            db.queryForList("SELECT code,name FROM fare_cities WHERE enabled=TRUE ORDER BY name"));
    }

    @GetMapping("/driver/documents")
    public Object own(@RequestHeader(value = "Authorization", required = false) String bearer) {
        return documents.read(user(bearer, "DRIVER"));
    }

    @PostMapping("/driver/documents")
    public Object submit(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestBody DriverDocuments.Form form) {
        return documents.submit(user(bearer, "DRIVER"), form);
    }

    @GetMapping("/admin/drivers/page")
    public Object drivers(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "") String review,
        @RequestParam(defaultValue = "") String work, @RequestParam(required = false) LocalDate from,
        @RequestParam(required = false) LocalDate to, @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "12") int size) {
        user(bearer, "ADMIN");
        return drivers.page(keyword, review, work, from, to, page, size);
    }

    @GetMapping("/admin/drivers/{id}/documents")
    public Object inspect(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id) {
        user(bearer, "ADMIN");
        drivers.detail(id);
        return documents.read(id);
    }

    public record Feedback(String feedback, String applicationId) {
    }

    @PostMapping("/admin/drivers/{id}/reject")
    public Object reject(@RequestHeader(value = "Authorization", required = false) String bearer, @PathVariable long id,
        @RequestBody Feedback feedback) {
        return drivers.reject(id, user(bearer, "ADMIN"), feedback.feedback(), feedback.applicationId());
    }

    @GetMapping("/admin/vehicles")
    public Object vehicles(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "") String city,
        @RequestParam(defaultValue = "") String type, @RequestParam(defaultValue = "") String binding,
        @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "12") int size) {
        user(bearer, "ADMIN");
        return vehicles.list(keyword, city, type, binding, page, size);
    }

    @PostMapping("/admin/vehicles")
    public Object create(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestBody VehicleArchive.Vehicle body) {
        return vehicles.save(user(bearer, "ADMIN"), body, false);
    }

    @PutMapping("/admin/vehicles")
    public Object edit(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestBody VehicleArchive.Vehicle body) {
        return vehicles.save(user(bearer, "ADMIN"), body, true);
    }

    @DeleteMapping("/admin/vehicles")
    public Object archive(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestParam String plate, @RequestParam String confirm) {
        vehicles.delete(user(bearer, "ADMIN"), plate, confirm);
        return Map.of("archived", true);
    }

    @GetMapping("/admin/vehicles/changes")
    public Object changes(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestParam String plate) {
        user(bearer, "ADMIN");
        return db.queryForList(
            "SELECT action_type,actor_id,details,created_at FROM ride_vehicle_changes WHERE plate_no=? ORDER BY id DESC",
            plate);
    }

    public record Passenger(long id, String username, String nickname, String avatarId, String phone,
        java.sql.Timestamp registeredAt, boolean enabled, long trips) {
    }

    @GetMapping("/admin/passengers")
    public Object passengers(@RequestParam(required = false) Boolean enabled,
        @RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "12") int size) {
        user(bearer, "ADMIN");
        int offset = VehicleArchive.offset(page, size);
        require(keyword.length() <= 80, 400, "搜索内容太长");
        String query = "%" + keyword.strip() + "%";
        String clause =
            """
                FROM ride_users u LEFT JOIN ride_identity i ON i.user_id=u.id LEFT JOIN ride_user_profiles p ON p.user_id=u.id
                WHERE u.role='PASSENGER' AND (u.username LIKE ? OR p.nickname LIKE ? OR i.phone LIKE ?)
                """;
        if (enabled != null) {
            clause += enabled ? " AND COALESCE(i.enabled,TRUE)=TRUE" : " AND i.enabled=FALSE";
        }
        var rows = db.query("""
            SELECT u.id,u.username,p.nickname,i.avatar_id,i.phone,i.registered_at,COALESCE(i.enabled,TRUE),
                   (SELECT COUNT(*) FROM ride_orders o WHERE o.passenger_id=u.id)
            """ + clause + " ORDER BY u.id DESC LIMIT " + size + " OFFSET " + offset,
            (r, n) -> new Passenger(r.getLong(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                r.getTimestamp(6), r.getBoolean(7), r.getLong(8)),
            query, query, query);
        return new VehicleArchive.Page<>(rows,
            db.queryForObject("SELECT COUNT(*) " + clause, Long.class, query, query, query), page, size);
    }
}
