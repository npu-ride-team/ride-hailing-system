package cn.npu.ride.integration;

import com.rh.dispatch.domain.port.DriverQualificationPort;
import com.rh.dispatch.domain.port.QualificationView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;

/**
 * 司机资格：直接读取统一库中的 {@code ride_users}。
 *
 * <p>原来通过 HTTP 调 B 的 user-service；收敛为单体后仍保留 Port 边界，
 * 但把一次网络往返换成一次同库查询。审核状态是唯一事实来源，C 侧不再维护副本。</p>
 */
@Component
public class LocalDriverQualificationPort implements DriverQualificationPort {

    private final JdbcTemplate db;

    public LocalDriverQualificationPort(JdbcTemplate db) {
        this.db = db;
    }

    @Override
    public Optional<QualificationView> get(String driverId) {
        long id;
        try {
            id = Long.parseLong(driverId);
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
        var rows = db.queryForList(
                "SELECT id, approved FROM ride_users WHERE id=? AND role='DRIVER'", id);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        boolean approved = Boolean.TRUE.equals(rows.get(0).get("approved"));
        return Optional.of(new QualificationView(
                driverId,
                approved ? "APPROVED" : "PENDING",
                false,
                approved ? "CAR-" + id : null,
                approved ? "陕A" + String.format("%05d", id) : null,
                approved ? "ECONOMY" : null,
                Set.of(),
                approved ? 1L : 0L));
    }
}
