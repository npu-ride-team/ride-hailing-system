package cn.npu.ride;

import cn.npu.ride.AuthService.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

import static cn.npu.ride.ApiError.require;

/** 仅查询当前身份有权查看的资金事实。对账不直接改写账务。 */
@RestController
@RequestMapping("/api/finance")
@Transactional(readOnly = true)
public class FinanceQueries {
    private final JdbcTemplate db;
    private final AuthService auth;

    public FinanceQueries(JdbcTemplate db, AuthService auth) {
        this.db = db;
        this.auth = auth;
    }

    static final String WITHDRAWAL = """
            SELECT w.*,v.expected_at,v.reviewed_at,v.reason FROM money_withdrawals w
            LEFT JOIN money_withdrawal_reviews v ON v.withdrawal_id=w.id
            """;
    static final String REFUND = """
            SELECT r.*,COALESCE(v.responsibility,'UNASSIGNED') AS responsibility,v.attempts,
                   v.last_checked,v.escalated,v.reviewer_id,v.reviewed_at,v.note
            FROM money_refunds r LEFT JOIN money_refund_reviews v ON v.refund_id=r.id
            """;

    private static void pagination(int page, int size) {
        require(page > 0 && page <= 1_000_000 && size >= 1 && size <= 100, 400, "页码或每页条数无效");
    }

    private Map<String,Object> page(String sql, String sort, List<Object> filters, int page, int size) {
        pagination(page, size);
        long count = db.queryForObject("SELECT COUNT(*) FROM (" + sql + ") rows_found", Long.class, filters.toArray());
        var args = new ArrayList<>(filters);
        args.add(size);
        args.add((page-1)*size);
        var items = db.queryForList(sql + " ORDER BY " + sort + " LIMIT ? OFFSET ?", args.toArray());
        return Map.of("items", items, "total", count, "page", page, "size", size);
    }

    @GetMapping("/withdrawals")
    public Object withdrawals(@RequestHeader(value="Authorization",required=false) String bearer,
                              @RequestParam(required=false) Integer page,
                              @RequestParam(defaultValue="100") int size,
                              @RequestParam(defaultValue="ALL") String status,
                              @RequestParam(required=false) Long ownerId) {
        User user = auth.user(bearer);
        require("DRIVER".equals(user.role()) || "ADMIN".equals(user.role()), 403, "无权查看提现记录");
        require(Set.of("ALL","PENDING","PAID","REJECTED").contains(status), 400, "提现状态无效");
        if ("DRIVER".equals(user.role())) {
            require(ownerId == null || ownerId == user.id(), 403, "只能查询本人提现");
            ownerId = user.id();
        }
        List<Object> params = new ArrayList<>();
        String sql = WITHDRAWAL + " WHERE 1=1";
        if (ownerId != null) {
            require(ownerId > 0, 400, "用户编号无效");
            sql += " AND w.owner_id=?";
            params.add(ownerId);
        }
        if (!"ALL".equals(status)) {
            sql += " AND w.status=?";
            params.add(status);
        }
        var result = page(sql, "w.created_at DESC,w.id DESC", params, page == null ? 1 : page, size);
        return page == null ? result.get("items") : result;
    }

    @GetMapping("/ledger")
    public Object ledger(@RequestHeader(value="Authorization",required=false) String bearer,
                         @RequestParam(required=false) Integer page, @RequestParam(defaultValue="100") int size) {
        User user = auth.user(bearer);
        var result = page("""
                SELECT id,delta,kind,reference_id,created_at FROM money_ledger WHERE owner_id=?
                """, "id DESC", List.of(user.id()), page == null ? 1 : page, size);
        if ("DRIVER".equals(user.role())) {
            @SuppressWarnings("unchecked") var rows = (List<Map<String,Object>>) result.get("items");
            for (var row : rows) {
                if (Set.of("INCOME","REFUND_DEBIT").contains(row.get("kind")))
                    row.put("reference_id", "流水 #" + row.get("id"));
            }
        }
        return page == null ? result.get("items") : result;
    }

    // 不关联乘客余额以外的伪扣款。教学微信/支付宝只产生司机收入和退款扣回。
    private static final String PAYMENTS = """
            SELECT 'PAYMENT' AS kind, p.id AS ref_id,p.order_id,p.driver_id AS owner_id,
                p.amount,p.status,p.created_at,c.attempts,c.last_checked,c.note,
                CASE
                  WHEN p.status IN ('UNKNOWN','PENDING') THEN
                    CASE WHEN c.escalated=TRUE THEN '待人工核对' ELSE '支付待核对' END
                  WHEN p.status='SUCCESS' AND (o.status<>'PAID' OR o.amount<>p.amount OR b.amount<>p.amount
                       OR b.order_id<>p.order_id OR o.driver_id<>p.driver_id OR o.passenger_id<>p.passenger_id)
                       THEN '订单、账单或支付不一致'
                  WHEN p.status='SUCCESS' AND (i.id IS NULL OR i.delta<>p.amount) THEN '收入流水不符'
                  WHEN p.status='SUCCESS' AND p.channel='BALANCE' AND (d.id IS NULL OR d.delta<>-p.amount)
                       THEN '余额扣款不符'
                  WHEN p.status='SUCCESS' AND (SELECT COUNT(*) FROM money_payments m
                       WHERE m.order_id=p.order_id AND m.status='SUCCESS')>1 THEN '订单重复支付'
                  WHEN p.status<>'SUCCESS' AND (i.id IS NOT NULL OR d.id IS NOT NULL) THEN '未成功却已入账'
                  ELSE NULL END AS issue
            FROM money_payments p JOIN ride_orders o ON o.id=p.order_id JOIN fare_bills b ON b.id=p.bill_id
            LEFT JOIN money_payment_checks c ON c.payment_id=p.id
            LEFT JOIN money_ledger i ON i.owner_id=p.driver_id AND i.kind='INCOME' AND i.reference_id=p.id
            LEFT JOIN money_ledger d ON d.owner_id=p.passenger_id AND d.kind='PAYMENT' AND d.reference_id=p.id
            """;
    private static final String REFUNDS = """
            SELECT 'REFUND' AS kind,r.id AS ref_id,r.order_id,p.driver_id AS owner_id,
                r.amount,r.status,r.created_at,v.attempts,v.last_checked,v.note,
                CASE
                  WHEN r.status='PENDING' THEN CASE WHEN v.escalated=TRUE THEN '退款超时' ELSE '退款待处理' END
                  WHEN r.status<>'SUCCESS' AND (d.id IS NOT NULL OR c.id IS NOT NULL) THEN '退款未成功却已记账'
                  WHEN r.status='SUCCESS' AND (p.status<>'SUCCESS' OR p.order_id<>r.order_id OR a.refund_id IS NULL)
                       THEN '退款与订单不符'
                  WHEN r.status='SUCCESS' AND (d.id IS NULL OR d.delta<>-r.amount) THEN '司机扣回不符'
                  WHEN r.status='SUCCESS' AND p.channel='BALANCE' AND (c.id IS NULL OR c.delta<>r.amount)
                       THEN '乘客退款到账不符'
                  WHEN (SELECT SUM(x.amount) FROM money_refunds x WHERE x.payment_id=p.id
                       AND x.status IN ('PENDING','SUCCESS')) > p.amount THEN '退款超额'
                  ELSE NULL END AS issue
            FROM money_refunds r JOIN money_payments p ON p.id=r.payment_id
            LEFT JOIN money_refund_reviews v ON v.refund_id=r.id
            LEFT JOIN ride_refund_receipt a ON a.refund_id=r.id AND a.order_id=r.order_id
            LEFT JOIN money_ledger d ON d.owner_id=p.driver_id AND d.kind='REFUND_DEBIT' AND d.reference_id=r.id
            LEFT JOIN money_ledger c ON c.owner_id=p.passenger_id AND c.kind='REFUND_CREDIT' AND c.reference_id=r.id
            """;
    private static final String WITHDRAWALS = """
            SELECT 'WITHDRAWAL' AS kind,w.id AS ref_id,NULL AS order_id,w.owner_id,w.amount,w.status,
                w.created_at,NULL AS attempts,v.reviewed_at AS last_checked,v.reason AS note,
                CASE
                  WHEN d.id IS NULL OR d.delta<>-w.amount THEN '提现冻结不符'
                  WHEN w.status='REJECTED' AND (c.id IS NULL OR c.delta<>w.amount) THEN '提现解冻不符'
                  WHEN w.status<>'REJECTED' AND c.id IS NOT NULL THEN '异常解冻'
                  WHEN w.status='PENDING' AND v.expected_at<CURRENT_TIMESTAMP THEN '提现审核超时'
                  ELSE NULL END AS issue
            FROM money_withdrawals w LEFT JOIN money_withdrawal_reviews v ON v.withdrawal_id=w.id
            LEFT JOIN money_ledger d ON d.owner_id=w.owner_id AND d.kind='WITHDRAW_HOLD' AND d.reference_id=w.id
            LEFT JOIN money_ledger c ON c.owner_id=w.owner_id AND c.kind='WITHDRAW_RELEASE' AND c.reference_id=w.id
            """;
    private static final String WALLETS = """
            SELECT 'WALLET' AS kind,CONCAT('#',w.owner_id) AS ref_id,NULL AS order_id,w.owner_id,w.balance AS amount,
                'BALANCE' AS status,MAX(l.created_at) AS created_at,NULL AS attempts,NULL AS last_checked,
                CONCAT('流水余额 ',COALESCE(SUM(l.delta),0)) AS note,
                CASE WHEN w.balance<>COALESCE(SUM(l.delta),0) THEN '钱包与流水不符' ELSE NULL END AS issue
            FROM money_wallets w LEFT JOIN money_ledger l ON w.owner_id=l.owner_id GROUP BY w.owner_id,w.balance
            """;
    private static final String MISSING = """
            SELECT 'ORDER' AS kind,CONCAT('#',o.id) AS ref_id,o.id AS order_id,o.driver_id AS owner_id,
                o.amount,o.status,o.created_at,NULL AS attempts,NULL AS last_checked,NULL AS note,'已支付订单缺支付流水' AS issue
            FROM ride_orders o WHERE o.status='PAID' AND NOT EXISTS (
                SELECT 1 FROM money_payments p WHERE p.order_id=o.id AND p.status='SUCCESS')
            """;

    // 孤立流水即使正好与钱包合计相等，也不能视为对账通过。
    private static final String UNMATCHED = """
            SELECT 'LEDGER' AS kind,CONCAT('#',l.id) AS ref_id,NULL AS order_id,l.owner_id,
                   l.delta AS amount,l.kind AS status,l.created_at,NULL AS attempts,NULL AS last_checked,
                   l.reference_id AS note,'流水缺业务依据' AS issue
            FROM money_ledger l
            LEFT JOIN money_wallets w ON w.owner_id=l.owner_id
            LEFT JOIN money_payments p ON p.id=l.reference_id AND (
                (l.kind='INCOME' AND l.owner_id=p.driver_id) OR
                (l.kind='PAYMENT' AND l.owner_id=p.passenger_id AND p.channel='BALANCE'))
            LEFT JOIN money_refunds r ON r.id=l.reference_id
            LEFT JOIN money_payments source_pay ON source_pay.id=r.payment_id AND (
                (l.kind='REFUND_DEBIT' AND l.owner_id=source_pay.driver_id) OR
                (l.kind='REFUND_CREDIT' AND l.owner_id=source_pay.passenger_id AND source_pay.channel='BALANCE'))
            LEFT JOIN money_withdrawals d ON d.id=l.reference_id AND l.owner_id=d.owner_id
                AND l.kind IN ('WITHDRAW_HOLD','WITHDRAW_RELEASE')
            LEFT JOIN money_topups t ON t.id=l.reference_id AND t.owner_id=l.owner_id AND t.amount=l.delta
                AND l.kind='DEMO_TOPUP'
            WHERE w.owner_id IS NULL OR (p.id IS NULL AND source_pay.id IS NULL AND d.id IS NULL AND t.id IS NULL)
            """;

    @GetMapping("/reconciliation")
    public Object reconciliation(@RequestHeader(value="Authorization", required=false) String bearer,
                                 @RequestParam(defaultValue="ALL") String kind,
                                 @RequestParam(defaultValue="true") boolean issuesOnly,
                                 @RequestParam(required=false) Long orderId,
                                 @RequestParam(defaultValue="1") int page,
                                 @RequestParam(defaultValue="20") int size) {
        AuthService.role(auth.user(bearer), "ADMIN");
        var sources = Map.of("PAYMENT",PAYMENTS, "REFUND",REFUNDS, "WITHDRAWAL",WITHDRAWALS,
                "WALLET",WALLETS, "ORDER",MISSING, "LEDGER",UNMATCHED);
        require(kind.equals("ALL") || sources.containsKey(kind), 400, "请选择有效的对账类型");
        String source = kind.equals("ALL") ? String.join(" UNION ALL ", sources.values()) : sources.get(kind);
        String sql = "SELECT * FROM (" + source + ") facts WHERE 1=1";
        var filters = new ArrayList<Object>();
        if (issuesOnly) sql += " AND issue IS NOT NULL";
        if (orderId != null) {
            require(orderId > 0, 400, "订单号无效");
            sql += " AND order_id=?";
            filters.add(orderId);
        }
        return page(sql, "created_at DESC,kind,ref_id", filters, page, size);
    }
}
