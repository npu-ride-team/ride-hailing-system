package cn.npu.ride;

import java.util.Map;
import java.util.List;

/** 车型以此为准。历史的非标规则可以审计，不能用于新的报价。 */
public final class VehicleTypes {
    private VehicleTypes() {}
    public static final List<String> ORDERED = List.of("ECONOMY", "STANDARD", "PREMIUM");
    public static final Map<String, String> ALL = Map.of(
            "ECONOMY", "经济型", "STANDARD", "标准型", "PREMIUM", "舒适型");
    public static List<String> supported(List<String> types) {
        return ORDERED.stream().filter(types::contains).toList();
    }
}
