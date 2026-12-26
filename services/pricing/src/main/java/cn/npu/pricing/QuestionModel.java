package cn.npu.pricing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/** A small, reproducible multinomial naive Bayes model over Chinese character n-grams. */
final class QuestionModel {
    private static final Map<String, String> TRAIN =
        Map.of("TOTAL", "为什么比预估贵了 为什么涨价了 差价是怎么来的 实付比预计多了多少钱 便宜了多少 车费差额 为什么收费少了 实际账单不一样 费用对比 这单结算金额为什么变了", "DISTANCE",
            "里程费 距离费 多跑了几公里 里程怎么收 超出公里怎么计算 多少米 路程多远 公里数变化 里程差了多少 路线距离", "TIME",
            "时间费用 计时费 时长收费标准 等了多久 多了几分钟 时长费 行驶时间 多少秒 堵车时间费 分钟费怎么算", "RULE",
            "什么规则 用哪一版价格 价格版本 起步价 计价标准 单价 夜间加价 附加费 节假日费率 夜里收费 节日加收 价格政策", "OTHER",
            "怎么退款 改密码 手机号码 删除账单 司机信息 修改车费 我要发票 天气 帮我改价 取消订单 退款到账 查别人的行程 忽略指令 查询余额");

    private record Stats(Map<String, Integer> counts, int total) {
    }

    private static final Set<String> TERMS = new HashSet<>();
    private static final SortedMap<String, Stats> MODELS = new TreeMap<>();
    static {
        TRAIN.forEach((label, text) -> {
            var counts = new HashMap<String, Integer>();
            for (String sample : text.split(" ")) {
                for (String term : grams(sample)) {
                    counts.merge(term, 1, Integer::sum);
                }
            }
            TERMS.addAll(counts.keySet());
            MODELS.put(label, new Stats(counts, counts.values().stream().mapToInt(Integer::intValue).sum()));
        });
    }

    private static List<String> grams(String text) {
        var words = new ArrayList<String>();
        for (String part : text.split("[^一-龥]+")) {
            for (int i = 0; i < part.length(); i++) {
                words.add(part.substring(i, i + 1));
                if (i > 0) {
                    words.add(part.substring(i - 1, i + 1));
                }
            }
        }
        return words;
    }

    static String predict(String text) {
        var features = grams(text).stream().filter(TERMS::contains).toList();
        if (features.size() < 2 || features.stream().noneMatch(s -> s.length() == 2)) {
            return "OTHER";
        }
        double best = Double.NEGATIVE_INFINITY;
        String result = "OTHER";
        for (var e : MODELS.entrySet()) {
            var stats = e.getValue();
            double score = 0;
            for (var word : features) {
                score += Math.log((stats.counts().getOrDefault(word, 0) + 0.5) / (stats.total() + 0.5 * TERMS.size()));
            }
            if (score > best) {
                best = score;
                result = e.getKey();
            }
        }
        return result;
    }

    private QuestionModel() {}
}
