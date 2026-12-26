package cn.npu.ride;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import static cn.npu.ride.ApiError.require;

/** 报价和订单共享的路线输入。定位派单必须提供两端坐标，历史文本记录允许为空。 */
public record TripRoute(@NotBlank @Size(max = 120) String origin, @NotBlank @Size(max = 120) String destination,
    @Digits(integer = 3, fraction = 6) @DecimalMin("-180") @DecimalMax("180") BigDecimal originLng,
    @Digits(integer = 2, fraction = 6) @DecimalMin("-90") @DecimalMax("90") BigDecimal originLat,
    @Digits(integer = 3, fraction = 6) @DecimalMin("-180") @DecimalMax("180") BigDecimal destLng,
    @Digits(integer = 2, fraction = 6) @DecimalMin("-90") @DecimalMax("90") BigDecimal destLat) {

    public void validate() {
        require(!origin.strip().equals(destination.strip()), 400, "起点和终点不能相同");
        if (originLng == null && originLat == null && destLng == null && destLat == null) {
            return;
        }
        require(originLng != null && originLat != null && destLng != null && destLat != null, 400, "请完整提供起终点坐标");
        require(originLng.compareTo(destLng) != 0 || originLat.compareTo(destLat) != 0, 400, "起终点坐标不能相同");
    }
}
