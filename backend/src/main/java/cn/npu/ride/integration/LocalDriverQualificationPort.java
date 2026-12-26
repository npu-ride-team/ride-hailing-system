package cn.npu.ride.integration;

import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rh.dispatch.domain.port.DriverQualificationPort;
import com.rh.dispatch.domain.port.QualificationView;

import cn.npu.ride.DriverEligibilityService;

/**
 * 司机资格：直接读取统一库中的 {@code ride_users}。
 *
 * <p>
 * 原来通过 HTTP 调 B 的 user-service；收敛为单体后仍保留 Port 边界， 但把一次网络往返换成一次同库查询。审核状态是唯一事实来源，C 侧不再维护副本。
 * </p>
 */
@Component
public class LocalDriverQualificationPort implements DriverQualificationPort {

    private final DriverEligibilityService eligibility;

    public LocalDriverQualificationPort(DriverEligibilityService eligibility) {
        this.eligibility = eligibility;
    }

    @Override
    public Optional<QualificationView> get(String driverId) {
        long id;
        try {
            id = Long.parseLong(driverId);
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
        return eligibility.find(id).map(row -> {
            boolean approved = Boolean.TRUE.equals(row.get("approved"));
            boolean eligible = Boolean.TRUE.equals(row.get("eligible"));
            String plate = (String)row.get("plateNo");
            return new QualificationView(driverId, approved ? "APPROVED" : "PENDING",
                Boolean.TRUE.equals(row.get("disabled")), eligible ? plate : null, plate,
                (String)row.get("vehicleType"), DriverEligibilityService.serviceTypes(row),
                row.get("cityCode") instanceof String city && !city.isBlank() ? Set.of(city) : Set.of(),
                eligible ? 1L : 0L);
        });
    }
}
