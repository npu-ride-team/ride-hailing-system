package cn.npu.payment;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.payment.Store.conflict;
import static cn.npu.payment.Store.id;
import static cn.npu.payment.Store.now;
import static cn.npu.payment.Store.number;
import static cn.npu.payment.Store.require;

@Service
class Funds {
    private final Store store;

    Funds(Store store) {
        this.store = store;
    }

    @Transactional
    public void resolveChannel(ChannelFact notice, String source) {
        conflict(notice.valid(), "渠道回执字段无效");
        boolean payment = notice.kind().equals("PAYMENT");
        var row = store.one(payment ? "SELECT id, order_id, channel, amount_fen FROM payments WHERE id=?" : """
            SELECT r.id, r.order_id, p.channel, r.amount_fen
            FROM refunds r JOIN payments p ON p.id=r.payment_id AND p.order_id=r.order_id
            WHERE r.id=?
            """, notice.referenceId());
        conflict(
            notice.referenceId().equals(row.get("id")) && notice.orderId() == number(row, "orderId")
                && notice.channel().equals(row.get("channel")) && notice.amountFen() == number(row, "amountFen"),
            "渠道回执与原业务单不匹配");
        boolean approved = notice.status().equals("SUCCESS");
        if (payment) {
            resolvePayment(notice.referenceId(), approved, source, null);
        } else {
            resolveRefund(notice.referenceId(), approved, source, null);
        }
    }

    Map<String, Object> replay(Peers.Actor actor, long order, Requests.Payment request) {
        var prior = store.all("SELECT * FROM payments WHERE order_id=? AND request_key=?", order, request.requestKey());
        if (prior.isEmpty()) {
            return null;
        }
        var payment = prior.get(0);
        require(number(payment, "passengerId") == actor.id(), HttpStatus.FORBIDDEN, "只能支付本人订单");
        boolean sameOutcome =
            "LEGACY".equals(payment.get("outcome")) || payment.get("outcome").equals(request.outcome());
        conflict(payment.get("channel").equals(request.channel()) && sameOutcome, "同一请求号的参数已变化");
        return payment;
    }

    @Transactional
    public Map<String, Object> pay(Peers.Actor actor, long orderId, Peers.Order order, Peers.Bill bill,
        Requests.Payment request) {
        require(order != null && order.id() == orderId && order.driverId() > 0, HttpStatus.CONFLICT, "订单还没有有效司机");
        require(order.passengerId() == actor.id(), HttpStatus.FORBIDDEN, "只能支付本人订单");
        require(
            bill != null && bill.orderId() == orderId && bill.passengerId() == actor.id() && bill.id() != null
                && !bill.id().isBlank() && bill.amountFen() > 0 && bill.amountFen() <= 999999999L,
            HttpStatus.CONFLICT, "账单与订单不匹配或金额超出允许范围");
        store.lockOrder(orderId);
        var prior = replay(actor, orderId, request);
        if (prior != null) {
            return prior;
        }
        conflict("PAYMENT_REQUESTED".equals(order.status()), "订单尚未请求收款");
        conflict(store.count("SELECT COUNT(*) FROM payments WHERE order_id=? AND status IN ('SUCCESS','UNKNOWN')",
            orderId) == 0, "已有成功或待补查支付");
        var id = id();
        var status = switch (request.outcome()) {
            case "FAILURE" -> "FAILED";
            case "UNKNOWN", "SUCCESS" -> request.outcome();
            default -> throw new IllegalArgumentException("Invalid simulated payment outcome");
        };
        FundFlow.PAYMENT.change(store, id, "NEW", status, bill.amountFen(), "PASSENGER", actor.id());
        store.db.update(
            "INSERT INTO payments(id,order_id,bill_id,passenger_id,driver_id,amount_fen,channel,outcome,status,request_key,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            id, orderId, bill.id(), actor.id(), order.driverId(), bill.amountFen(), request.channel(),
            request.outcome(), status, request.requestKey(), now());
        if (!"FAILED".equals(status)) {
            store.lockPair(actor.id(), order.driverId());
            if ("BALANCE".equals(request.channel())) {
                store.move(actor.id(), -bill.amountFen(), "PAYMENT_DEBIT", id);
                if ("SUCCESS".equals(status)) {
                    store.capture(actor.id(), "PAYMENT_DEBIT", id, bill.amountFen());
                }
            }
            if ("SUCCESS".equals(status)) {
                creditDriver(orderId, order.driverId(), id, bill.amountFen());
            }
        }
        return payment(id);
    }

    Map<String, Object> payment(String id) {
        return store.one("SELECT * FROM payments WHERE id=?", id);
    }

    private void creditDriver(long order, long driver, String id, long amount) {
        store.move(driver, amount, "INCOME", id);
        store.event("PAYMENT_SUCCEEDED", order, id, null, amount);
    }

    @Transactional
    public Map<String, Object> resolvePayment(String id, boolean approved) {
        return resolvePayment(id, approved, "POLL", null);
    }

    @Transactional
    public Map<String, Object> resolvePayment(String id, boolean approved, String source, Long actorId) {
        long order = number(payment(id), "orderId");
        store.lockOrder(order);
        var payment = payment(id);
        String status = approved ? "SUCCESS" : "FAILED";
        long passenger = number(payment, "passengerId"), driver = number(payment, "driverId"),
            amount = number(payment, "amountFen");
        if (!FundFlow.PAYMENT.change(store, id, (String)payment.get("status"), status, amount, source, actorId)) {
            return payment;
        }
        store.lockPair(passenger, driver);
        if ("BALANCE".equals(payment.get("channel"))) {
            if (approved) {
                store.capture(passenger, "PAYMENT_DEBIT", id, amount);
            } else {
                store.move(passenger, amount, "PAYMENT_RELEASE", id);
            }
        }
        if (approved) {
            creditDriver(order, driver, id, amount);
        }
        store.db.update("UPDATE payments SET status=? WHERE id=?", status, id);
        return payment(id);
    }

    @Transactional
    public Map<String, Object> refund(long order, Peers.Actor actor, Requests.Refund request) {
        store.lockOrder(order);
        var prior = store.all("SELECT * FROM refunds WHERE order_id=? AND request_key=?", order, request.requestKey());
        if (!prior.isEmpty()) {
            var refund = prior.get(0);
            conflict(
                number(refund, "amountFen") == request.amountFen() && refund.get("reason").equals(request.reason()),
                "同一退款请求的参数已变化");
            return refund;
        }
        var payment = store.one("SELECT * FROM payments WHERE order_id=? AND status='SUCCESS'", order);
        long reserved = store.count(
            "SELECT COALESCE(SUM(amount_fen),0) FROM refunds WHERE payment_id=? AND status IN ('PROCESSING','SUCCESS')",
            payment.get("id"));
        conflict(request.amountFen() <= number(payment, "amountFen") - reserved, "超过剩余可退金额");
        var id = id();
        long driver = number(payment, "driverId");
        FundFlow.REFUND.change(store, id, "NEW", "PROCESSING", request.amountFen(), "ADMIN", actor.id());
        store.wallet(driver);
        store.move(driver, -request.amountFen(), "REFUND_HOLD", id);
        store.db.update(
            "INSERT INTO refunds(id,payment_id,order_id,amount_fen,reason,actor_id,status,request_key,created_at) VALUES(?,?,?,?,?,?,'PROCESSING',?,?)",
            id, payment.get("id"), order, request.amountFen(), request.reason(), actor.id(), request.requestKey(),
            now());
        return store.one("SELECT * FROM refunds WHERE id=?", id);
    }

    @Transactional
    public Map<String, Object> resolveRefund(String id, boolean approved) {
        return resolveRefund(id, approved, "POLL", null);
    }

    @Transactional
    public Map<String, Object> resolveRefund(String id, boolean approved, String source, Long actorId) {
        var lookup = store.one("SELECT order_id FROM refunds WHERE id=?", id);
        long order = number(lookup, "orderId");
        store.lockOrder(order);
        var refund = store.one("SELECT * FROM refunds WHERE id=?", id);
        String status = approved ? "SUCCESS" : "FAILED";
        if (!FundFlow.REFUND.change(store, id, (String)refund.get("status"), status, number(refund, "amountFen"),
            source, actorId)) {
            return refund;
        }
        String paymentId = (String)refund.get("paymentId");
        var payment = payment(paymentId);
        long passenger = number(payment, "passengerId"), driver = number(payment, "driverId"),
            amount = number(refund, "amountFen");
        store.lockPair(passenger, driver);
        if (approved) {
            store.capture(driver, "REFUND_HOLD", id, amount);
            if ("BALANCE".equals(payment.get("channel"))) {
                store.move(passenger, amount, "REFUND_CREDIT", id);
            }
            store.event("REFUND_SUCCEEDED", order, paymentId, id, amount);
        } else {
            store.move(driver, amount, "REFUND_RELEASE", id);
        }
        store.db.update("UPDATE refunds SET status=?,settled_at=? WHERE id=?", status, now(), id);
        return store.one("SELECT * FROM refunds WHERE id=?", id);
    }
}
