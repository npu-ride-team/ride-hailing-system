package cn.npu.ride;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

/** 教学收付款。订单状态只由 OrderService 改变，资金状态、流水与通知在同一事务中落库。 */
@Service
public class FinanceService {
    private final JdbcTemplate db;
    private final OrderService orders;
    private final AuthService auth;
    private final PaymentUpdates updates;
    private final Inbox inbox;
    private final Clock clock;
    private final SplitService splits;

    public FinanceService(JdbcTemplate db, OrderService orders, AuthService auth, PaymentUpdates updates, Inbox inbox,
        Clock clock, SplitService splits) {
        this.splits = splits;
        this.inbox = inbox;
        this.clock = clock;
        this.db = db;
        this.orders = orders;
        this.auth = auth;
        this.updates = updates;
    }

    static void amount(BigDecimal value) {
        require(value != null && value.signum() > 0 && value.scale() <= 2
            && value.compareTo(new BigDecimal("9999999.99")) <= 0, 400, "金额必须为正数，最多两位小数");
    }

    static String channel(String c) {
        require(c != null && Set.of("BALANCE", "WECHAT", "ALIPAY").contains(c), 400, "不支持的支付方式");
        return c;
    }

    private Map<String, Object> order(long id) {
        return orders.locked(id);
    }

    private void lockWallet(long owner) {
        require(!db.queryForList("SELECT id FROM ride_users WHERE id=? FOR UPDATE", owner).isEmpty(), 404, "用户不存在");
        if (db.queryForList("SELECT owner_id FROM money_wallets WHERE owner_id=? FOR UPDATE", owner).isEmpty()) {
            db.update("INSERT INTO money_wallets(owner_id,balance) VALUES (?,0)", owner);
        }
    }

    private void move(long owner, BigDecimal delta, String kind, String reference) {
        lockWallet(owner);
        // 平台占比 100% 或分币舍入时，司机仍有一条零额凭证供对账。
        if (delta.signum() != 0) {
            require(db.update("UPDATE money_wallets SET balance=balance+? WHERE owner_id=? AND balance+?>=0", delta,
                owner, delta) == 1, 409, "钱包可用余额不足");
        }
        db.update("INSERT INTO money_ledger(owner_id,delta,kind,reference_id) VALUES (?,?,?,?)", owner, delta, kind,
            reference);
    }

    @Transactional
    public Object wallet(AuthService.User user) {
        lockWallet(user.id());
        var wallet = db.queryForMap("SELECT * FROM money_wallets WHERE owner_id=?", user.id());
        if ("DRIVER".equals(user.role())) {
            var reserved = splits.reserved(user.id());
            wallet.put("pending_refunds", reserved);
            wallet.put("withdrawal_hold",
                db.queryForObject(
                    "SELECT COALESCE(SUM(amount),0) FROM money_withdrawals WHERE owner_id=? AND status='PENDING'",
                    BigDecimal.class, user.id()));
            wallet.put("withdrawable", ((BigDecimal)wallet.get("balance")).subtract(reserved).max(BigDecimal.ZERO));
            var today = FundsIncome.today(db, user.id(), clock.instant());
            wallet.put("today_income", today.income());
            wallet.put("today_refunds", today.refunds());
            wallet.put("today_net", today.net());
        }
        return wallet;
    }

    public Object summary(AuthService.User user) {
        return db.queryForMap("""
            SELECT COALESCE(SUM(CASE WHEN kind='INCOME' THEN delta ELSE 0 END),0) AS income,
                   COALESCE(SUM(CASE WHEN kind='REFUND_DEBIT' THEN -delta ELSE 0 END),0) AS refunded,
                   COALESCE(SUM(delta),0) AS ledger_balance FROM money_ledger WHERE owner_id=?
            """, user.id());
    }

    @Transactional
    public Object preference(AuthService.User user, String channel) {
        role(user, "PASSENGER");
        lockWallet(user.id());
        db.update("UPDATE money_wallets SET default_channel=? WHERE owner_id=?", channel(channel), user.id());
        return wallet(user);
    }

    private void reauth(AuthService.User user, String password) {
        auth.verifyPassword(user.id(), password);
    }

    @Transactional
    public Object topup(AuthService.User admin, long owner, BigDecimal value, String key, String password) {
        role(admin, "ADMIN");
        reauth(admin, password);
        amount(value);
        lockWallet(owner);
        var old =
            db.queryForList("SELECT * FROM money_topups WHERE owner_id=? AND request_key=? FOR UPDATE", owner, key);
        if (!old.isEmpty()) {
            require(((BigDecimal)old.getFirst().get("amount")).compareTo(value) == 0, 409, "同一请求键金额不一致");
            return old.getFirst();
        }
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO money_topups(id,owner_id,amount,request_key,actor_id) VALUES (?,?,?,?,?)", id, owner,
            value, key, admin.id());
        move(owner, value, "DEMO_TOPUP", id);
        inbox.send(owner, "余额变动", "教学余额已充值 " + value + " 元。", null);
        return db.queryForMap("SELECT * FROM money_topups WHERE id=?", id);
    }

    /** 付款页只展示最终账单。报价或未结算订单不作为付款凭证。 */
    public record Checkout(long orderId, String orderStatus, String billId, BigDecimal amount, BigDecimal distanceKm,
        BigDecimal durationMinutes, String paymentId, String channel, String status, BigDecimal refunded,
        BigDecimal refundable, boolean canPay, BigDecimal pendingRefund, String refundStatus) {
    }

    @Transactional(readOnly = true)
    public Checkout checkout(AuthService.User user, long orderId) {
        var order = orders.detail(user, orderId);
        var bills = db.queryForList("SELECT * FROM fare_bills WHERE order_id=?", orderId);
        require(!bills.isEmpty(), 409, "行程尚未结算，请等待最终账单");
        var bill = bills.get(0);
        var value = verifiedAmount(order, bill);
        // 成功或仍待核对的支付优先于失败的历史尝试。
        var payments = db.queryForList("""
            SELECT id,channel,status FROM money_payments WHERE order_id=?
            ORDER BY CASE status WHEN 'SUCCESS' THEN 0 WHEN 'UNKNOWN' THEN 1
                                 WHEN 'PENDING' THEN 2 ELSE 3 END, created_at DESC, id DESC LIMIT 1
            """, orderId);
        Map<String, Object> payment = payments.isEmpty() ? Map.of() : payments.get(0);
        var status = (String)payment.getOrDefault("status", "UNPAID");
        var sums = db.queryForMap("""
            SELECT COALESCE(SUM(CASE WHEN status='SUCCESS' THEN amount ELSE 0 END),0.00) AS refunded,
                   COALESCE(SUM(CASE WHEN status='PENDING' THEN amount ELSE 0 END),0.00) AS pending,
                   COUNT(CASE WHEN status='FAILED' THEN 1 END) AS failed
            FROM money_refunds WHERE order_id=?
            """, orderId);
        BigDecimal refunded = (BigDecimal)sums.get("refunded");
        BigDecimal pending = (BigDecimal)sums.get("pending");
        String refundStatus = pending.signum() > 0 ? "PENDING" : refunded.compareTo(value) >= 0 ? "FULL"
            : refunded.signum() > 0 ? "PARTIAL" : number(sums, "failed") > 0 ? "FAILED" : "NONE";
        var orderStatus = (String)order.get("status");
        boolean canPay = "PASSENGER".equals(user.role()) && "PAYMENT_REQUESTED".equals(orderStatus)
            && ("UNPAID".equals(status) || "FAILED".equals(status));
        boolean driver = "DRIVER".equals(user.role());
        return new Checkout(orderId, orderStatus, (String)bill.get("id"), value, (BigDecimal)bill.get("distance_km"),
            (BigDecimal)bill.get("duration_minutes"), driver ? null : (String)payment.get("id"),
            driver ? null : (String)payment.get("channel"), status, refunded,
            "SUCCESS".equals(status) ? value.subtract(refunded).subtract(pending) : BigDecimal.ZERO, canPay, pending,
            refundStatus);
    }

    private BigDecimal verifiedAmount(Map<String, Object> order, Map<String, Object> bill) {
        BigDecimal value = (BigDecimal)bill.get("amount");
        require(order.get("driver_id") != null && value.signum() > 0
            && value.compareTo((BigDecimal)order.get("amount")) == 0, 409, "订单与账单不符，请联系管理员核对");
        return value;
    }

    @Transactional
    public Object pay(AuthService.User passenger, long orderId, String key, String channel, String outcome) {
        role(passenger, "PASSENGER");
        channel(channel);
        require(outcome != null && Set.of("SUCCESS", "FAILURE", "UNKNOWN").contains(outcome), 400, "不支持的模拟结果");
        var order = order(orderId);
        require(number(order, "passenger_id") == passenger.id(), 403, "只能支付自己的订单");
        var previous = db.queryForList("SELECT * FROM money_payments WHERE order_id=? AND request_key=?", orderId, key);
        if (!previous.isEmpty()) {
            var recorded = previous.getFirst();
            require(recorded.get("channel").equals(channel), 409, "重复请求方式不一致");
            if ("SUCCESS".equals(recorded.get("status")) && !"PAID".equals(order.get("status"))) {
                require(evidence(recorded) == Evidence.COMPLETE, 409, "缺少完整支付流水，请联系管理员核对");
                orders.confirmPayment(orderId);
            }
            return recorded;
        }
        require("PAYMENT_REQUESTED".equals(order.get("status")), 409, "订单不是待支付状态");
        require(db.queryForObject("""
            SELECT COUNT(*) FROM money_payments WHERE order_id=? AND status IN ('SUCCESS','PENDING','UNKNOWN')
            """, Integer.class, orderId) == 0, 409, "已有成功或待补查支付，请先查询");
        var bills = db.queryForList("SELECT * FROM fare_bills WHERE order_id=?", orderId);
        require(!bills.isEmpty(), 409, "请先完成实际账单结算");
        var bill = bills.getFirst();
        String id = UUID.randomUUID().toString();
        db.update("""
            INSERT INTO money_payments(id,order_id,bill_id,passenger_id,driver_id,amount,channel,status,request_key)
            VALUES (?,?,?,?,?,?,?,'PENDING',?)
            """, id, orderId, bill.get("id"), passenger.id(), order.get("driver_id"), verifiedAmount(order, bill),
            channel, key);
        if (outcome.equals("SUCCESS")) {
            complete(id);
        } else {
            String state = outcome.equals("FAILURE") ? "FAILED" : "UNKNOWN";
            db.update("UPDATE money_payments SET status=? WHERE id=?", state, id);
            updates.result(orderId, state);
            inbox.parties(orderId, "支付结果", "FAILED".equals(state) ? "本次教学支付失败，未扣款，可重新支付。" : "支付结果待核对，请勿重复支付。");
            if ("UNKNOWN".equals(state)) {
                inbox.admins("待核对支付", "请核对本次教学支付的实际结果。", orderId);
            }
        }
        return db.queryForMap("SELECT * FROM money_payments WHERE id=?", id);
    }

    private void complete(String id) {
        var payment = db.queryForMap("SELECT * FROM money_payments WHERE id=? FOR UPDATE", id);
        require(Set.of("PENDING", "UNKNOWN").contains(payment.get("status")), 409, "该支付不能确认成功");
        long passenger = number(payment, "passenger_id"), driver = number(payment, "driver_id");
        // 与退款保持同样的锁顺序。
        lockWallet(Math.min(passenger, driver));
        lockWallet(Math.max(passenger, driver));
        BigDecimal value = (BigDecimal)payment.get("amount");
        if ("BALANCE".equals(payment.get("channel"))) {
            move(passenger, value.negate(), "PAYMENT", id);
        }
        var shares = splits.recordPayment(id, number(payment, "order_id"), value);
        move(driver, shares.driver(), "INCOME", id);
        db.update("UPDATE money_payments SET status='SUCCESS' WHERE id=?", id);
        orders.confirmPayment(number(payment, "order_id"));
        inbox.send(passenger, "支付成功", "教学支付 " + value + " 元已完成。", number(payment, "order_id"));
        inbox.send(driver, "支付成功",
            "车费 " + value + " 元，平台分成 " + shares.platform() + " 元，司机收入 " + shares.driver() + " 元已入账。",
            number(payment, "order_id"));
    }

    private boolean overdue(Map<String, Object> row, Duration duration) {
        return !((Timestamp)row.get("created_at")).toInstant().plus(duration).isAfter(clock.instant());
    }

    private Map<String, Object> lockedPayment(String id) {
        var ids = db.queryForList("SELECT order_id FROM money_payments WHERE id=?", Long.class, id);
        require(!ids.isEmpty(), 404, "支付不存在");
        order(ids.getFirst());
        return db.queryForMap("SELECT * FROM money_payments WHERE id=? FOR UPDATE", id);
    }

    /** 教学渠道仅以已有账务事实自动确认。没有完整证据时不重扣，不猜测结果。 */
    private enum Evidence {
        NONE, COMPLETE, CONFLICT
    }

    private Evidence evidence(Map<String, Object> payment) {
        // 旧数据或人工更正异常时，即使流水金额看似足够也不得确认另一张账单。
        int matching = db.queryForObject("""
            SELECT COUNT(*) FROM money_payments p
            JOIN ride_orders o ON o.id=p.order_id AND o.passenger_id=p.passenger_id AND o.driver_id=p.driver_id
            JOIN fare_bills b ON b.id=p.bill_id AND b.order_id=o.id
            WHERE p.id=? AND o.amount=p.amount AND b.amount=p.amount
              AND o.status IN ('PAID','PAYMENT_REQUESTED')
              AND NOT EXISTS (SELECT 1 FROM money_payments m WHERE m.order_id=p.order_id
                              AND m.status='SUCCESS' AND m.id<>p.id)
            """, Integer.class, payment.get("id"));
        if (matching != 1) {
            return Evidence.CONFLICT;
        }
        var rows = db.queryForList("""
            SELECT owner_id,kind,delta FROM money_ledger
            WHERE reference_id=? AND kind IN ('PAYMENT','INCOME')
            """, payment.get("id"));
        var proof = splits.paymentProof((String)payment.get("id"));
        if (rows.isEmpty()) {
            return proof.recorded() ? Evidence.CONFLICT : Evidence.NONE;
        }
        if (!proof.valid()) {
            return Evidence.CONFLICT;
        }
        BigDecimal amount = (BigDecimal)payment.get("amount");
        boolean debit = false, income = false;
        for (var row : rows) {
            if ("PAYMENT".equals(row.get("kind")) && number(row, "owner_id") == number(payment, "passenger_id")
                && amount.negate().compareTo((BigDecimal)row.get("delta")) == 0) {
                debit = true;
            } else if ("INCOME".equals(row.get("kind")) && number(row, "owner_id") == number(payment, "driver_id")
                && proof.driver().compareTo((BigDecimal)row.get("delta")) == 0) {
                income = true;
            } else {
                return Evidence.CONFLICT;
            }
        }
        return income && debit == "BALANCE".equals(payment.get("channel")) ? Evidence.COMPLETE : Evidence.CONFLICT;
    }

    private void paymentCheck(String id, Long reviewer, boolean resolved, String note) {
        Timestamp now = Timestamp.from(clock.instant());
        db.update("""
            INSERT INTO money_payment_checks(payment_id,attempts,last_checked,reviewer_id,reviewed_at,note)
            VALUES (?,1,?,?,?,?) ON DUPLICATE KEY UPDATE attempts=attempts+1,
            last_checked=?,reviewer_id=?,reviewed_at=?,note=?
            """, id, now, reviewer, resolved ? now : null, note, now, reviewer, resolved ? now : null, note);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recheckPayment(String id) {
        var payment = lockedPayment(id);
        long orderId = number(payment, "order_id");
        if ("SUCCESS".equals(payment.get("status"))) {
            if (evidence(payment) == Evidence.COMPLETE) {
                orders.confirmPayment(orderId);
                db.update("DELETE FROM money_payment_sync_retries WHERE payment_id=?", id);
            } else {
                alertPaymentSync(id, orderId);
            }
            return;
        }
        if (!Set.of("PENDING", "UNKNOWN").contains(payment.get("status"))) {
            return;
        }
        var proof = evidence(payment);
        if (proof == Evidence.COMPLETE) {
            postResult(payment, null, true);
            return;
        }
        boolean conflict = proof == Evidence.CONFLICT;
        paymentCheck(id, null, false, conflict ? "流水不符，需人工核对" : "尚未查到入账流水，请核对教学渠道结果");
        if ((conflict || overdue(payment, Duration.ofMinutes(15))) && db.update("""
            UPDATE money_payment_checks SET escalated=TRUE WHERE payment_id=? AND escalated=FALSE
            """, id) == 1) {
            inbox.admins("支付待核对", conflict ? "流水不符，已暂停入账，请核查。" : "支付超过 15 分钟仍待核对，请及时处理。", orderId);
            inbox.parties(orderId, "支付待核对", "支付已转交管理员核对，请勿重复支付。");
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void alertPaymentSync(String id, long orderId) {
        if (db.update("""
            UPDATE money_payment_sync_retries SET alerted=TRUE WHERE payment_id=? AND alerted=FALSE
            AND EXISTS (SELECT 1 FROM ride_orders WHERE id=? AND status='PAYMENT_REQUESTED')
            """, id, orderId) == 1) {
            inbox.admins("支付同步待核对", "支付记录已成功，订单仍待支付。请核对账单与原始流水，勿重复扣款。", orderId);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object resolve(AuthService.User admin, String id, boolean success, String password) {
        role(admin, "ADMIN");
        reauth(admin, password);
        var payment = lockedPayment(id);
        if ((success ? "SUCCESS" : "FAILED").equals(payment.get("status"))) {
            return payment;
        }
        require(Set.of("UNKNOWN", "PENDING").contains(payment.get("status")), 409, "支付已核对，不能反向确认");
        var proof = evidence(payment);
        require(proof != Evidence.CONFLICT && (success || proof == Evidence.NONE), 409, "已有资金流水，请先核对账务");
        if (success) {
            if (proof == Evidence.NONE) {
                complete(id);
                paymentCheck(id, admin.id(), true, "人工确认成功并入账");
            } else {
                postResult(payment, admin.id(), true);
            }
        } else {
            postResult(payment, admin.id(), false);
        }
        return db.queryForMap("SELECT * FROM money_payments WHERE id=?", id);
    }

    private void postResult(Map<String, Object> payment, Long reviewer, boolean success) {
        String id = (String)payment.get("id");
        long orderId = number(payment, "order_id");
        db.update("UPDATE money_payments SET status=? WHERE id=?", success ? "SUCCESS" : "FAILED", id);
        if (success) {
            orders.confirmPayment(orderId);
        } else {
            updates.result(orderId, "FAILED");
        }
        paymentCheck(id, reviewer, true, success ? "已核对原始流水，恢复支付状态" : "人工确认未扣款");
        inbox.parties(orderId, "支付结果", success ? "原支付流水已核实，支付成功。" : "已核实本次支付失败，可重新发起支付。");
    }

    public Object payments(AuthService.User u, long id) {
        orders.detail(u, id);
        if ("DRIVER".equals(u.role())) {
            return db.queryForList("""
                SELECT order_id,bill_id,amount,status,created_at FROM money_payments
                WHERE order_id=? ORDER BY created_at
                """, id);
        }
        return db.queryForList("SELECT * FROM money_payments WHERE order_id=? ORDER BY created_at", id);
    }

    public Map<String, String> payoutAccount(AuthService.User user) {
        role(user, "DRIVER");
        var labels = db.queryForList("SELECT account_label FROM money_payout_accounts WHERE owner_id=?", String.class,
            user.id());
        return Map.of("accountLabel", labels.isEmpty() ? "" : labels.get(0));
    }

    @Transactional
    public Map<String, String> bindPayoutAccount(AuthService.User user, String account, String password) {
        role(user, "DRIVER");
        reauth(user, password);
        require(account != null && !account.isBlank() && account.length() <= 80
            && account.codePoints().noneMatch(Character::isISOControl), 400, "请输入有效的模拟收款账户");
        lockWallet(user.id());
        String label = account.strip();
        db.update("""
            INSERT INTO money_payout_accounts(owner_id, account_label) VALUES(?,?)
            ON DUPLICATE KEY UPDATE account_label=?
            """, user.id(), label, label);
        return Map.of("accountLabel", label);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object withdraw(AuthService.User driver, BigDecimal value, String account, String key, String password) {
        role(driver, "DRIVER");
        reauth(driver, password);
        amount(value);
        lockWallet(driver.id());
        var previous = db.queryForList("""
            SELECT * FROM money_withdrawals WHERE owner_id=? AND request_key=? FOR UPDATE
            """, driver.id(), key);
        if (!previous.isEmpty()) {
            var old = previous.getFirst();
            require(((BigDecimal)old.get("amount")).compareTo(value) == 0 && old.get("account_label").equals(account),
                409, "提现重复请求参数不一致");
            return withdrawal((String)old.get("id"));
        }
        var labels = db.queryForList("SELECT account_label FROM money_payout_accounts WHERE owner_id=? FOR UPDATE",
            String.class, driver.id());
        require(!labels.isEmpty(), 409, "请先绑定模拟收款账户");
        require(labels.getFirst().equals(account), 409, "收款账户已变化，请刷新后确认");
        require(available(driver.id()).subtract(splits.reserved(driver.id())).compareTo(value) >= 0, 409,
            "可提现金额不足，请核对余额和待处理退款");
        String id = UUID.randomUUID().toString();
        move(driver.id(), value.negate(), "WITHDRAW_HOLD", id);
        db.update("""
            INSERT INTO money_withdrawals(id,owner_id,amount,account_label,status,request_key)
            VALUES (?,?,?,?,'PENDING',?)
            """, id, driver.id(), value, account, key);
        db.update("INSERT INTO money_withdrawal_reviews(withdrawal_id,expected_at) VALUES (?,?)", id,
            Timestamp.from(clock.instant().plus(Duration.ofDays(1))));
        inbox.send(driver.id(), "提现受理", "教学提现 " + value + " 元已冻结，预计 24 小时内审核。", null);
        inbox.admins("提现审核", "司机 #" + driver.id() + " 提交了 " + value + " 元的教学提现申请。", null);
        return withdrawal(id);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> lookupWithdrawal(AuthService.User user, String key) {
        role(user, "DRIVER");
        var rows = db.queryForList("""
            SELECT id,amount,status,created_at FROM money_withdrawals
            WHERE owner_id=? AND request_key=?
            """, user.id(), key);
        // 事务未提交时也可能查不到，不能据此认定失败或发起另一笔申请。
        return rows.isEmpty() ? Map.of("found", false) : Map.of("found", true, "withdrawal", rows.getFirst());
    }

    private Map<String, Object> withdrawal(String id) {
        return db.queryForMap(FinanceQueries.WITHDRAWAL + " WHERE w.id=?", id);
    }

    private BigDecimal available(long owner) {
        return db.queryForObject("SELECT balance FROM money_wallets WHERE owner_id=? FOR UPDATE", BigDecimal.class,
            owner);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object reviewWithdrawal(AuthService.User admin, String id, boolean approve, String password, String reason) {
        role(admin, "ADMIN");
        reauth(admin, password);
        // 与申请和同键重试一致，先锁钱包再锁申请，避免审核与重试相互等待。
        var owners = db.queryForList("SELECT owner_id FROM money_withdrawals WHERE id=?", Long.class, id);
        require(!owners.isEmpty(), 404, "提现不存在");
        long owner = owners.getFirst();
        lockWallet(owner);
        var rows = db.queryForList("SELECT * FROM money_withdrawals WHERE id=? AND owner_id=? FOR UPDATE", id, owner);
        require(!rows.isEmpty(), 404, "提现不存在");
        var w = rows.getFirst();
        String status = approve ? "PAID" : "REJECTED";
        if (status.equals(w.get("status"))) {
            return withdrawal(id);
        }
        require("PENDING".equals(w.get("status")), 409, "提现已处理");
        String comment = reviewNote(approve, reason, "审核通过");
        if (!approve) {
            move(owner, (BigDecimal)w.get("amount"), "WITHDRAW_RELEASE", id);
        } else {
            require(available(owner).compareTo(splits.reserved(owner)) >= 0, 409, "待退款金额不足，请先处理冲突或驳回提现解冻");
        }
        db.update("UPDATE money_withdrawals SET status=?,reviewer_id=? WHERE id=?", status, admin.id(), id);
        // 首次审核老数据时也补齐时效和审核记录。
        db.update("""
            INSERT INTO money_withdrawal_reviews(withdrawal_id,expected_at,reviewed_at,reason)
            VALUES (?,?,CURRENT_TIMESTAMP,?)
            ON DUPLICATE KEY UPDATE reviewed_at=CURRENT_TIMESTAMP,reason=?
            """, id, Timestamp.from(((Timestamp)w.get("created_at")).toInstant().plus(Duration.ofDays(1))), comment,
            comment);
        inbox.send(owner, "提现结果", w.get("amount") + " 元教学提现" + (approve ? "已模拟到账" : "已驳回并解冻") + "，" + comment, null);
        return withdrawal(id);
    }

    private static String reviewNote(boolean approve, String note, String fallback) {
        String text = note == null ? "" : note.strip();
        require(text.length() <= 200 && (approve || !text.isBlank()), 400, "驳回时请填写原因，最多 200 字");
        return text.isBlank() ? fallback : text;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object refund(AuthService.User admin, long orderId, BigDecimal value, String key, String reason,
        String password) {
        return refund(admin, orderId, value, key, reason, password, "UNASSIGNED");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object refund(AuthService.User admin, long orderId, BigDecimal value, String key, String reason,
        String password, String responsibility) {
        role(admin, "ADMIN");
        reauth(admin, password);
        amount(value);
        require(reason != null && !reason.isBlank() && reason.length() <= 200, 400, "请填写退款原因，最多 200 字");
        String party = responsibility == null ? "UNASSIGNED" : responsibility;
        require(Set.of("DRIVER", "PLATFORM", "PASSENGER", "OTHER", "UNASSIGNED").contains(party), 400, "责任方无效");
        var paidOrder = order(orderId);
        var previous = db.queryForList("SELECT id FROM money_refunds WHERE order_id=? AND request_key=? FOR UPDATE",
            String.class, orderId, key);
        if (!previous.isEmpty()) {
            var r = refundRecord(previous.getFirst());
            require(((BigDecimal)r.get("amount")).compareTo(value) == 0 && r.get("reason").equals(reason)
                && r.get("responsibility").equals(party), 409, "退款重复请求参数不一致");
            return r;
        }
        var rows =
            db.queryForList("SELECT * FROM money_payments WHERE order_id=? AND status='SUCCESS' FOR UPDATE", orderId);
        require(rows.size() == 1 && "PAID".equals(paidOrder.get("status")), 409, "请先核对订单和成功支付");
        var payment = rows.getFirst();
        BigDecimal occupied = db.queryForList("""
            SELECT amount FROM money_refunds WHERE order_id=? AND status IN ('SUCCESS','PENDING') FOR UPDATE
            """, BigDecimal.class, orderId).stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        require(occupied.add(value).compareTo((BigDecimal)payment.get("amount")) <= 0, 409, "退款超过剩余可退金额");
        String id = UUID.randomUUID().toString();
        db.update("""
            INSERT INTO money_refunds(id,order_id,payment_id,amount,status,request_key,reason,actor_id)
            VALUES (?,?,?,?,'PENDING',?,?,?)
            """, id, orderId, payment.get("id"), value, key, reason, admin.id());
        db.update("INSERT INTO money_refund_reviews(refund_id,responsibility) VALUES (?,?)", id, party);
        settleRefund(payment, id, value, true, null, "已退回原支付渠道");
        return refundRecord(id);
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number)row.get(key)).longValue();
    }

    private Map<String, Object> refundRecord(String id) {
        return db.queryForMap(FinanceQueries.REFUND + " WHERE r.id=?", id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object reviewRefund(AuthService.User admin, String id, boolean approve, String password, String note) {
        role(admin, "ADMIN");
        reauth(admin, password);
        return retryRefund(id, admin.id(), approve, reviewNote(approve, note, "核对后退回原支付渠道"));
    }

    // 补查先读订单号再等行锁，锁到手后要看到前一笔并发退款刚提交的累计金额。
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recheckRefund(String id) {
        retryRefund(id, null, true, "资金恢复，自动退回原支付渠道");
    }

    private Object retryRefund(String id, Long reviewer, boolean approve, String comment) {
        var ids = db.queryForList("SELECT order_id FROM money_refunds WHERE id=?", Long.class, id);
        require(!ids.isEmpty(), 404, "退款不存在");
        var order = order(ids.getFirst());
        var row = db.queryForMap("SELECT * FROM money_refunds WHERE id=? FOR UPDATE", id);
        if (!"PENDING".equals(row.get("status"))) {
            require(reviewer == null || (approve ? "SUCCESS" : "FAILED").equals(row.get("status")), 409, "退款已处理");
            return refundRecord(id);
        }
        var payment = db.queryForMap("SELECT * FROM money_payments WHERE id=? FOR UPDATE", row.get("payment_id"));
        require("PAID".equals(order.get("status")) && "SUCCESS".equals(payment.get("status"))
            && number(payment, "order_id") == ids.getFirst(), 409, "请核对支付事实");
        db.update("""
            INSERT INTO money_refund_reviews(refund_id) VALUES (?)
            ON DUPLICATE KEY UPDATE refund_id=?
            """, id, id);
        if (approve) {
            settleRefund(payment, id, (BigDecimal)row.get("amount"), false, reviewer, comment);
        } else {
            finishRefund(id, "FAILED", reviewer, comment);
            inbox.parties(ids.getFirst(), "退款未通过", "退款 " + row.get("amount") + " 元未执行，" + comment);
        }
        return refundRecord(id);
    }

    /** 订单锁内占用可退额。余额不足时留在待处理队列，两端均不记成功流水。 */
    private void settleRefund(Map<String, Object> payment, String id, BigDecimal value, boolean first, Long reviewer,
        String note) {
        // 新申请、人工重试和自动补查共用此入口。原支付与账单、双方流水不符时不能退款。
        if (evidence(payment) != Evidence.COMPLETE) {
            String reason = "原支付账单或流水不符，请先核对账务";
            require(!first && reviewer == null, 409, reason);
            // 自动补查不放款，仍更新轮转时间，避免坏账长期占满每批的 50 个名额。
            db.update("""
                UPDATE money_refund_reviews SET attempts=attempts+1,last_checked=CURRENT_TIMESTAMP,note=?
                WHERE refund_id=?
                """, reason, id);
            return;
        }
        long passenger = number(payment, "passenger_id"), driver = number(payment, "driver_id");
        long orderId = number(payment, "order_id");
        lockWallet(Math.min(passenger, driver));
        lockWallet(Math.max(passenger, driver));
        var shares = splits.refundShares((String)payment.get("id"), value);
        if (available(driver).compareTo(shares.driver()) < 0) {
            String message = "司机余额不足，请核对提现冻结及后续入账";
            db.update("""
                UPDATE money_refund_reviews SET last_checked=CURRENT_TIMESTAMP,attempts=attempts+1,
                    note=?,reviewer_id=COALESCE(?,reviewer_id) WHERE refund_id=?
                """, message, reviewer, id);
            if (first) {
                inbox.parties(orderId, "退款处理中", value + " 元退款已登记，尚未到账，请勿重复申请。");
                inbox.admins("退款待核对", message + "，待退 " + value + " 元。", orderId);
            } else {
                var row = refundRecord(id);
                if (overdue(row, Duration.ofDays(1)) && db.update("""
                    UPDATE money_refund_reviews SET escalated=TRUE WHERE refund_id=? AND escalated=FALSE
                    """, id) == 1) {
                    inbox.admins("退款超时", "退款待处理超过 24 小时，请人工核对。", orderId);
                }
            }
            return;
        }
        splits.recordRefund(id, shares);
        move(driver, shares.driver().negate(), "REFUND_DEBIT", id);
        if ("BALANCE".equals(payment.get("channel"))) {
            move(passenger, value, "REFUND_CREDIT", id);
        }
        finishRefund(id, "SUCCESS", reviewer, note);
        orders.recordRefund(orderId, id);
        inbox.parties(orderId, "退款成功", "已按原支付方式完成 " + value + " 元教学退款，详见订单资金记录。");
    }

    private void finishRefund(String id, String state, Long reviewer, String note) {
        require(db.update("UPDATE money_refunds SET status=? WHERE id=? AND status='PENDING'", state, id) == 1, 409,
            "退款已处理");
        db.update("""
            UPDATE money_refund_reviews SET attempts=attempts+1,last_checked=CURRENT_TIMESTAMP,
                reviewed_at=CURRENT_TIMESTAMP,reviewer_id=?,note=? WHERE refund_id=?
            """, reviewer, note, id);
    }

    public Object refunds(AuthService.User u, long id) {
        orders.detail(u, id);
        if ("DRIVER".equals(u.role())) {
            return db.queryForList("""
                SELECT r.order_id,r.amount,r.status,r.created_at,c.reviewed_at
                FROM money_refunds r LEFT JOIN money_refund_reviews c ON c.refund_id=r.id
                WHERE r.order_id=? ORDER BY r.created_at,r.id
                """, id);
        }
        if ("PASSENGER".equals(u.role())) {
            return db.queryForList("""
                SELECT r.id,r.order_id,r.amount,r.status,r.reason,r.created_at,c.reviewed_at,
                       CASE WHEN r.status='FAILED' THEN c.note ELSE NULL END AS note
                FROM money_refunds r LEFT JOIN money_refund_reviews c ON c.refund_id=r.id
                WHERE r.order_id=? ORDER BY r.created_at,r.id
                """, id);
        }
        return db.queryForList(FinanceQueries.REFUND + " WHERE r.order_id=? ORDER BY r.created_at,r.id", id);
    }
}
