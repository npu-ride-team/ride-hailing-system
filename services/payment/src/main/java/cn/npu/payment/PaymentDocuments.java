package cn.npu.payment;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.payment.Store.number;

@RestController
@RequestMapping("/api/finance/orders/{order}")
class PaymentDocuments {
    private final Peers peers;
    private final Store store;

    PaymentDocuments(Peers peers, Store store) {
        this.peers = peers;
        this.store = store;
    }

    private long passenger(String bearer) {
        var actor = peers.identity(bearer);
        actor.require("PASSENGER");
        return actor.id();
    }

    // Return the original attempt and any other attempt blocking a new payment in one snapshot.
    // Do not disclose other request keys, including those from the passenger's other devices.
    @GetMapping("/payment-attempts")
    List<Map<String, Object>> attempts(@RequestHeader("Authorization") String bearer, @PathVariable long order,
        @RequestParam(defaultValue = "") String requestKey) {
        var rows = store.all("""
            SELECT id,order_id,bill_id,amount_fen,channel,status,created_at,
                   CASE WHEN request_key=? THEN 1 ELSE 0 END AS original_attempt
            FROM payments WHERE order_id=? AND passenger_id=? ORDER BY created_at,id
            """, requestKey, order, passenger(bearer));
        rows.forEach(PaymentDocuments::formatOrderId);
        return rows;
    }

    @GetMapping("/payments/{id}/receipt")
    Map<String, Object> receipt(@RequestHeader("Authorization") String bearer, @PathVariable long order,
        @PathVariable String id) {
        // On an UNKNOWN → SUCCESS transition the income is posted later than the initial request.
        var row = store.one("""
            SELECT p.id,p.order_id,p.bill_id,p.amount_fen,p.channel,p.status,e.created_at AS paid_at
            FROM payments p JOIN entries e ON e.reference_id=p.id AND e.owner_id=p.driver_id AND e.kind='INCOME'
            WHERE p.order_id=? AND p.id=? AND p.passenger_id=? AND p.status='SUCCESS'
            """, order, id, passenger(bearer));
        formatOrderId(row);
        return row;
    }

    // BIGINT order IDs may exceed the exact range of a JavaScript number.
    private static void formatOrderId(Map<String, Object> row) {
        row.put("orderId", Long.toString(number(row, "orderId")));
    }

    record RefundQuota(long paidFen, long refundedFen, long processingFen, long remainingFen) {
    }

    @GetMapping("/refund-quota")
    RefundQuota quota(@RequestHeader("Authorization") String bearer, @PathVariable long order) {
        peers.identity(bearer).require("ADMIN");
        // Funds.refund rechecks availability under the order lock when the application is submitted.
        var totals = store.one("""
            SELECT COALESCE(MAX(p.amount_fen),0) AS paid_fen,
                   COALESCE(SUM(CASE WHEN r.status='SUCCESS' THEN r.amount_fen ELSE 0 END),0) AS refunded_fen,
                   COALESCE(SUM(CASE WHEN r.status='PROCESSING' THEN r.amount_fen ELSE 0 END),0) AS processing_fen
            FROM payments p LEFT JOIN refunds r ON r.payment_id=p.id
            WHERE p.order_id=? AND p.status='SUCCESS'
            """, order);
        long paid = number(totals, "paidFen");
        long refunded = number(totals, "refundedFen");
        long processing = number(totals, "processingFen");
        return new RefundQuota(paid, refunded, processing, paid - refunded - processing);
    }
}
