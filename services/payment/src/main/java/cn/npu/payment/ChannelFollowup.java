package cn.npu.payment;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "funds.channel-poll", havingValue = "true")
class ChannelFollowup {
    private static final Logger LOG = LoggerFactory.getLogger(ChannelFollowup.class);
    private final Store store;
    private final Peers peers;
    private final Funds funds;
    private String paymentCursor = "", refundCursor = "";

    ChannelFollowup(Store store, Peers peers, Funds funds) {
        this.store = store;
        this.peers = peers;
        this.funds = funds;
    }

    void poll() {
        paymentCursor = check("payments", "PAYMENT", paymentCursor, """
            SELECT id FROM payments WHERE status='UNKNOWN' AND channel IN ('ALIPAY','WECHAT')
            AND id>? ORDER BY id LIMIT 20
            """);
        refundCursor = check("refunds", "REFUND", refundCursor, """
            SELECT r.id FROM refunds r JOIN payments p ON p.id=r.payment_id AND p.order_id=r.order_id
            WHERE r.status='PROCESSING' AND p.channel IN ('ALIPAY','WECHAT')
            AND r.id>? ORDER BY r.id LIMIT 20
            """);
    }

    private String check(String kind, String expectedKind, String cursor, String sql) {
        var rows = store.all(sql, cursor);
        for (Map<String, Object> row : rows) {
            String id = (String)row.get("id");
            cursor = id;
            try {
                ChannelFact result = peers.channelStatus(kind, id);
                if (result == null || "UNKNOWN".equals(result.status())) {
                    continue;
                }
                // Even a valid receipt for another pending transaction must never be applied.
                Store.conflict(expectedKind.equals(result.kind()) && id.equals(result.referenceId()), "渠道回执与查询单号不匹配");
                funds.resolveChannel(result, "POLL");
            } catch (RuntimeException problem) {
                LOG.warn("channel_followup_pending kind={} reference={} error={}", kind, id,
                    problem.getClass().getSimpleName());
            }
        }
        return rows.size() == 20 ? cursor : "";
    }
}
