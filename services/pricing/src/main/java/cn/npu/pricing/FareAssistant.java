package cn.npu.pricing;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.pricing.PricingError.check;

/** Read-only retrieval. Every numeric fact comes from the authorised quote, bill or pinned rule. */
@RestController
class FareAssistant {
    private final FareExplanationApi api;
    private final JdbcTemplate db;
    private final EvidenceWriter writer;

    FareAssistant(FareExplanationApi api, JdbcTemplate db, EvidenceWriter writer) {
        this.api = api;
        this.db = db;
        this.writer = writer;
    }

    record Question(@NotBlank @Size(max = 200) String question) {
    }

    record Citation(String billId, String quoteId, String ruleId, String city, String vehicle, int version) {
    }

    record Reply(String intent, String answer, Citation citation, String engine) {
    }

    record RuleFacts(String id, long included, long perKm, long perMinute, long base) {
    }

    @PostMapping("/api/pricing/orders/{orderId}/assistant")
    Reply answer(@PathVariable long orderId, @RequestHeader(value = "Authorization", required = false) String auth,
        @RequestBody @Valid Question input) {
        var result = api.explain(orderId, auth);
        var bill = result.bill();
        var quote = result.quote();
        var change = result.change();
        String intent = QuestionModel.predict(input.question());
        if (intent.equals("OTHER")) {
            return new Reply(intent, "我只能解释这张账单的差额、里程、时长和计价规则。", null, "local");
        }
        var rules = db.query("""
            SELECT r.id,r.included_meters,r.per_km_fen,r.per_minute_fen,r.base_fen
            FROM pricing_rule r JOIN pricing_quote q ON q.rule_id=r.id
            WHERE q.id=? AND q.passenger_id=? AND r.city_code=? AND r.vehicle_type=? AND r.rule_version=?
            """, (rs, n) -> new RuleFacts(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)),
            quote.id(), bill.passengerId(), bill.cityCode(), bill.vehicleType(), bill.ruleVersion());
        check(rules.size() == 1 && quote.id().equals(bill.quoteId()), 409, "未找到原始计费依据");
        var r = rules.get(0);
        var citation =
            new Citation(bill.id(), quote.id(), r.id(), bill.cityCode(), bill.vehicleType(), bill.ruleVersion());
        String total =
            "预估" + yuan(quote.amountFen()) + "，实际" + yuan(bill.amountFen()) + "，总额" + delta(change.amountFen()) + "。";
        String distance = "预估" + quote.distanceMeters() + "米，实际" + bill.distanceMeters() + "米，里程费"
            + delta(change.distanceFen()) + "。";
        String duration =
            "预估" + quote.durationSeconds() + "秒，实际" + bill.durationSeconds() + "秒，时长费" + delta(change.timeFen()) + "。";
        String km = "含" + r.included() + "米，超出部分每公里" + yuan(r.perKm()) + "。";
        String minute = "每分钟" + yuan(r.perMinute()) + "。";
        String base =
            "起步价" + yuan(r.base()) + "，夜间加收" + yuan(bill.nightFen()) + "，节假日加收" + yuan(bill.holidayFen()) + "。";
        List<String> facts = switch (intent) {
            case "DISTANCE" -> List.of(distance, km);
            case "TIME" -> List.of(duration, minute);
            case "RULE" -> List.of(base, km, minute);
            default -> List.of(total, distance, duration, "基础费用（含附加费）" + delta(change.baseFen()) + "。");
        };
        var text = writer.write(intent, facts);
        return new Reply(intent, text.body(), citation, text.engine());
    }

    static String yuan(long fen) {
        return BigDecimal.valueOf(fen, 2).toPlainString() + "元";
    }

    static String delta(long fen) {
        return fen == 0 ? "不变" : (fen > 0 ? "增加" : "减少") + yuan(Math.abs(fen));
    }
}
