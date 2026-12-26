package cn.npu.payment;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;

/** Three-neighbour case retrieval. Examples are simulated review cases, never user data. */
final class DifferenceGuide {
    private enum Case {
        ROUND("与小额舍入差异相似，复核费率、分元换算和舍入时点。"), REVERSED("与借贷方向相反的样例相似，复核收入与扣回方向。"), DOUBLE("与重复金额样例相似，核对渠道回执、业务单和幂等键。"),
        UNIT("与百倍单位差异相似，核对传输单位和导入转换。"), OTHER("比对业务单、流水及过账时间，确认金额差异原因。");

        final String advice;

        Case(String advice) {
            this.advice = advice;
        }
    }

    private record Example(long expected, long actual, Case type) {
        double ratio() {
            // Preserve direction and compress the 100:1 scale of yuan/fen conversions.
            return Math.copySign(Math.log1p(Math.abs((double)actual / expected)), (double)actual / expected);
        }

        double gap() {
            return Math.log1p(Math.abs((double)actual - expected));
        }

        double distance(Example other) {
            return Math.hypot(ratio() - other.ratio(), (gap() - other.gap()) / 10);
        }
    }

    private static final List<Example> LIBRARY = List.of(new Example(1000, 999, Case.ROUND),
        new Example(800, 801, Case.ROUND), new Example(-2300, -2302, Case.ROUND),
        new Example(1000, -1000, Case.REVERSED), new Example(-300, 300, Case.REVERSED),
        new Example(5000, -5000, Case.REVERSED), new Example(500, 1000, Case.DOUBLE),
        new Example(-2000, -4000, Case.DOUBLE), new Example(3500, 7000, Case.DOUBLE), new Example(35, 3500, Case.UNIT),
        new Example(-500, -50000, Case.UNIT), new Example(3000, 300000, Case.UNIT), new Example(5000, 50, Case.UNIT),
        new Example(600, 6, Case.UNIT), new Example(-800, -8, Case.UNIT), new Example(1200, 1100, Case.OTHER),
        new Example(2400, 2800, Case.OTHER), new Example(-5000, -4000, Case.OTHER));

    static String suggest(ItemReconciliation.Difference diff) {
        if (diff.issue().contains("冻结")) {
            return "核对冻结、释放或实际扣款的先后顺序。";
        }
        if (diff.issue().contains("分录")) {
            return "核对原单和借贷方向，确认对应分录是否完整。";
        }
        if (diff.expectedFen() == 0 || diff.actualFen() == 0) {
            return "按单号核实是否漏记、多记或归属账户有误。";
        }
        var query = new Example(diff.expectedFen(), diff.actualFen(), Case.OTHER);
        var closest = LIBRARY.stream().sorted(Comparator.comparingDouble(query::distance)).limit(3).toList();
        if (query.distance(closest.get(0)) > 0.16) {
            return Case.OTHER.advice;
        }
        var votes = new EnumMap<Case, Integer>(Case.class);
        for (var example : closest) {
            if (votes.merge(example.type(), 1, Integer::sum) >= 2) {
                return example.type().advice;
            }
        }
        return Case.OTHER.advice;
    }

    private DifferenceGuide() {}
}
