package cn.npu.ride;

import cn.npu.ride.AuthService.User;
import com.rh.common.time.Times;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.*;

import static cn.npu.ride.ApiError.require;

/** 仅查询当前身份有权查看的资金事实。对账不直接改写账务。 */
@RestController
@RequestMapping("/api/finance")
@Transactional(readOnly = true)
public class FinanceQueries {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final FinanceRevenue revenue;

    public FinanceQueries(JdbcTemplate db, AuthService auth, FinanceRevenue revenue) {
        this.db = db;
        this.auth = auth;
        this.revenue = revenue;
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

    // 仅关联该笔支付的实际参与人。充值、提现、历史孤立流水没有订单号，仍须计入余额变动。
    private static final String LEDGER_ORDERS = """
            LEFT JOIN money_refunds r ON l.kind IN ('REFUND_CREDIT','REFUND_DEBIT') AND r.id=l.reference_id
            LEFT JOIN money_payments p ON p.id=CASE WHEN l.kind IN ('PAYMENT','INCOME')
                                                    THEN l.reference_id ELSE r.payment_id END
              AND (r.id IS NULL OR r.order_id=p.order_id)
              AND ((l.kind IN ('PAYMENT','REFUND_CREDIT') AND p.passenger_id=l.owner_id)
                OR (l.kind IN ('INCOME','REFUND_DEBIT') AND p.driver_id=l.owner_id))
            """;

    @GetMapping("/ledger")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object ledger(@RequestHeader(value="Authorization",required=false) String bearer,
                         @RequestParam(required=false) Integer page, @RequestParam(defaultValue="100") int size,
                         @RequestParam(defaultValue="ALL") String direction, @RequestParam(required=false) Long orderId,
                         @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to) {
        User user = auth.user(bearer);
        pagination(page == null ? 1 : page, size);
        require(Set.of("ALL","IN","OUT").contains(direction), 400, "资金方向无效");
        require(orderId == null || orderId > 0, 400, "订单编号无效");
        require((from == null || from.getYear() >= 1 && from.getYear() <= 9999)
                && (to == null || to.getYear() >= 1 && to.getYear() <= 9999), 400, "日期无效");
        require(from == null || to == null || !from.isAfter(to), 400, "起始日期不能晚于结束日期");
        var args = new ArrayList<Object>();
        String where = " WHERE l.owner_id=?";
        args.add(user.id());
        if ("IN".equals(direction)) where += " AND l.delta>0";
        if ("OUT".equals(direction)) where += " AND l.delta<0";
        if (orderId != null) {
            where += " AND p.order_id=?";
            args.add(orderId);
        }
        if (from != null) {
            where += " AND l.created_at>=?";
            args.add(Timestamp.from(Times.startOfDay(from)));
        }
        if (to != null) {
            where += " AND l.created_at<?";
            args.add(Timestamp.from(Times.endOfDayExclusive(to)));
        }
        // 不按订单筛选时，汇总仅扫描本人的流水，无需逐笔回查支付与退款表。
        var result = page == null ? null : db.queryForMap("""
                SELECT COUNT(*) AS total,
                       COALESCE(SUM(CASE WHEN l.delta>0 THEN l.delta ELSE 0 END),0) AS inflow,
                       COALESCE(SUM(CASE WHEN l.delta<0 THEN -l.delta ELSE 0 END),0) AS outflow
                FROM money_ledger l
                """ + (orderId == null ? "" : LEDGER_ORDERS) + where, args.toArray());
        args.add(size);
        args.add(page == null ? 0 : (page-1)*size);
        var rows = db.queryForList("""
                SELECT l.id,l.delta,l.kind,l.reference_id,l.created_at,p.order_id FROM money_ledger l
                """ + LEDGER_ORDERS + where + " ORDER BY l.id DESC LIMIT ? OFFSET ?", args.toArray());
        if ("DRIVER".equals(user.role())) {
            for (var row : rows) {
                if (Set.of("INCOME","REFUND_DEBIT").contains(row.get("kind")))
                    row.put("reference_id", "流水 #" + row.get("id"));
            }
        }
        if (page == null) return rows;
        return Map.of("items", rows, "page", page, "size", size, "total", result.get("total"),
                "inflow", result.get("inflow"), "outflow", result.get("outflow"));
    }

    // 直接从待处理的业务单进入操作，避免前端拿一串 UUID 猜测对应的申请。
    private static final Map<String,String> TASKS = Map.of(
        "PAYMENT", """
            SELECT p.id,p.order_id,p.passenger_id AS owner_id,p.amount,p.created_at,p.status,p.channel,
                   COALESCE(t.display_name,u.nickname,CONCAT('乘客 #',p.passenger_id)) AS name,
                   COALESCE(c.note,'请核实乘客是否已付款') AS note
            FROM money_payments p LEFT JOIN money_payment_checks c ON c.payment_id=p.id
            LEFT JOIN ride_parties t ON t.order_id=p.order_id AND t.party='PASSENGER'
            LEFT JOIN ride_user_profiles u ON u.user_id=p.passenger_id
            WHERE p.status IN ('PENDING','UNKNOWN')
            """,
        "REFUND", """
            SELECT r.id,r.order_id,p.passenger_id AS owner_id,r.amount,r.created_at,r.status,
                   COALESCE(t.display_name,u.nickname,CONCAT('乘客 #',p.passenger_id)) AS name,
                   r.reason AS note,v.note AS review_note,p.driver_id
            FROM money_refunds r JOIN money_payments p ON p.id=r.payment_id
            LEFT JOIN money_refund_reviews v ON v.refund_id=r.id
            LEFT JOIN ride_parties t ON t.order_id=r.order_id AND t.party='PASSENGER'
            LEFT JOIN ride_user_profiles u ON u.user_id=p.passenger_id
            WHERE r.status='PENDING'
            """,
        "WITHDRAWAL", """
            SELECT w.id,w.owner_id,w.amount,w.created_at,w.status,
                   COALESCE(u.nickname,CONCAT('司机 #',w.owner_id)) AS name,
                   w.account_label AS note,v.expected_at
            FROM money_withdrawals w LEFT JOIN money_withdrawal_reviews v ON v.withdrawal_id=w.id
            LEFT JOIN ride_user_profiles u ON u.user_id=w.owner_id
            WHERE w.status='PENDING'
            """);

    private Map<String,Object> tasks(String kind, int page, int size) {
        require(TASKS.containsKey(kind),400,"请选择待办类型");
        return page(TASKS.get(kind), "created_at,id", List.of(), page, size);
    }

    @GetMapping("/tasks")
    public Object taskPage(@RequestHeader(value="Authorization",required=false) String bearer,
                           @RequestParam String kind, @RequestParam(defaultValue="1") int page,
                           @RequestParam(defaultValue="20") int size) {
        AuthService.role(auth.user(bearer),"ADMIN");
        return tasks(kind,page,size);
    }

    // 保留旧订单原有全额入账口径。已退款按实际完成的分账流水汇总，挂起申请单独显示。
    private static final String SPLITS = """
            SELECT p.order_id,o.city,f.vehicle_type,p.driver_id,
                   COALESCE(t.display_name,u.nickname,CONCAT('司机 #',p.driver_id)) AS driver_name,
                   i.created_at AS paid_at,p.amount,
                   COALESCE(s.platform_rate,0) AS platform_rate,COALESCE(s.platform_amount,0) AS platform_amount,
                   COALESCE(s.driver_amount,p.amount) AS driver_amount,
                   COALESCE(r.refunded,0) AS refunded,COALESCE(r.pending_refund,0) AS pending_refund,
                   COALESCE(r.platform_refund,0) AS platform_refund,COALESCE(r.driver_refund,0) AS driver_refund,
                   COALESCE(s.platform_amount,0)-COALESCE(r.platform_refund,0) AS platform_net,
                   COALESCE(s.driver_amount,p.amount)-COALESCE(r.driver_refund,0) AS driver_net
                   %s
            FROM money_payments p
            JOIN ride_orders o ON o.id=p.order_id
            JOIN fare_bills b ON b.id=p.bill_id
            JOIN fare_rules f ON f.id=b.rule_id
            JOIN money_ledger i ON i.owner_id=p.driver_id AND i.kind='INCOME' AND i.reference_id=p.id
            LEFT JOIN ride_parties t ON t.order_id=p.order_id AND t.party='DRIVER'
            LEFT JOIN ride_user_profiles u ON u.user_id=p.driver_id
            LEFT JOIN money_payment_splits s ON s.payment_id=p.id
            LEFT JOIN (
                SELECT a.payment_id,
                       SUM(CASE WHEN a.status='SUCCESS' THEN a.amount ELSE 0 END) AS refunded,
                       SUM(CASE WHEN a.status='PENDING' THEN a.amount ELSE 0 END) AS pending_refund,
                       SUM(CASE WHEN a.status='SUCCESS' THEN COALESCE(x.platform_amount,0) ELSE 0 END) AS platform_refund,
                       SUM(CASE WHEN a.status='SUCCESS' THEN COALESCE(x.driver_amount,a.amount) ELSE 0 END) AS driver_refund
                FROM money_refunds a LEFT JOIN money_refund_splits x ON x.refund_id=a.id
                WHERE a.status IN ('PENDING','SUCCESS') GROUP BY a.payment_id
            ) r ON r.payment_id=p.id
            %s
            WHERE p.status='SUCCESS'
            """;

    @GetMapping("/splits")
    public Object splits(@RequestHeader(value="Authorization",required=false) String bearer,
                         @RequestParam(required=false) Long orderId, @RequestParam(required=false) String city,
                         @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int size) {
        return splitPage(auth.user(bearer),orderId,city,page,size);
    }

    private Map<String,Object> splitPage(User user, Long orderId, String city, int page, int size) {
        boolean admin = "ADMIN".equals(user.role());
        require(admin || "DRIVER".equals(user.role()),403,"无权查看订单分账");
        String sql = admin ? SPLITS.formatted("""
                ,p.id AS payment_id,p.passenger_id,p.channel,
                COALESCE(a.display_name,h.nickname,CONCAT('乘客 #',p.passenger_id)) AS passenger_name
                ""","""
                LEFT JOIN ride_parties a ON a.order_id=p.order_id AND a.party='PASSENGER'
                LEFT JOIN ride_user_profiles h ON h.user_id=p.passenger_id
                """) : SPLITS.formatted("","");
        var params = new ArrayList<>();
        if (!admin) {
            sql += " AND p.driver_id=?";
            params.add(user.id());
        }
        if (orderId != null) {
            require(orderId > 0,400,"订单号无效");
            sql += " AND p.order_id=?";
            params.add(orderId);
        }
        if (city != null && !city.isBlank()) {
            require(city.length() <= 40,400,"城市名称过长");
            sql += " AND o.city=?";
            params.add(city.strip());
        }
        return page(sql,"i.created_at DESC,i.id DESC",params,page,size);
    }

    @GetMapping("/overview")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object overview(@RequestHeader(value="Authorization",required=false) String bearer) {
        User admin = auth.user(bearer);
        AuthService.role(admin,"ADMIN");
        var result = revenue.overview();
        result.put("orders",splitPage(admin,null,null,1,8).get("items"));
        result.put("pending", Map.of("payments",tasks("PAYMENT",1,8),
                "refunds",tasks("REFUND",1,8),"withdrawals",tasks("WITHDRAWAL",1,8)));
        return result;
    }

    // 乘客支付全款，司机只入账分成，各自按对应金额对账。
    private static final String PAYMENTS = """
            SELECT 'PAYMENT' AS kind, p.id AS ref_id,p.order_id,p.driver_id AS owner_id,
                p.amount,p.status,p.created_at,c.attempts,c.last_checked,c.note,
                CASE
                  WHEN p.status IN ('UNKNOWN','PENDING') THEN
                    CASE WHEN c.escalated=TRUE THEN '待人工核对' ELSE '支付待核对' END
                  WHEN p.status='SUCCESS' AND (o.status<>'PAID' OR o.amount<>p.amount OR b.amount<>p.amount
                       OR b.order_id<>p.order_id OR o.driver_id<>p.driver_id OR o.passenger_id<>p.passenger_id)
                       THEN '订单、账单或支付不一致'
                  WHEN p.status='SUCCESS' AND (
                       (a.order_id IS NOT NULL AND s.payment_id IS NULL)
                       OR s.platform_rate<>COALESCE(a.platform_rate,0)
                       OR s.driver_amount+s.platform_amount<>p.amount
                       OR s.platform_amount<>ROUND(p.amount*s.platform_rate/100,2)) THEN '支付分账不符'
                  WHEN p.status='SUCCESS' AND (i.id IS NULL OR i.delta<>COALESCE(s.driver_amount,p.amount)) THEN '收入流水不符'
                  WHEN p.status='SUCCESS' AND p.channel='BALANCE' AND (d.id IS NULL OR d.delta<>-p.amount)
                       THEN '余额扣款不符'
                  WHEN p.status='SUCCESS' AND (SELECT COUNT(*) FROM money_payments m
                       WHERE m.order_id=p.order_id AND m.status='SUCCESS')>1 THEN '订单重复支付'
                  WHEN p.status<>'SUCCESS' AND (i.id IS NOT NULL OR d.id IS NOT NULL OR s.payment_id IS NOT NULL) THEN '未成功却已入账'
                  ELSE NULL END AS issue
            FROM money_payments p JOIN ride_orders o ON o.id=p.order_id JOIN fare_bills b ON b.id=p.bill_id
            LEFT JOIN money_payment_checks c ON c.payment_id=p.id
            LEFT JOIN money_order_splits a ON a.order_id=p.order_id
            LEFT JOIN money_payment_splits s ON s.payment_id=p.id
            LEFT JOIN money_ledger i ON i.owner_id=p.driver_id AND i.kind='INCOME' AND i.reference_id=p.id
            LEFT JOIN money_ledger d ON d.owner_id=p.passenger_id AND d.kind='PAYMENT' AND d.reference_id=p.id
            """;
    private static final String REFUNDS = """
            SELECT 'REFUND' AS kind,r.id AS ref_id,r.order_id,p.driver_id AS owner_id,
                r.amount,r.status,r.created_at,v.attempts,v.last_checked,v.note,
                CASE
                  WHEN r.status='PENDING' THEN CASE WHEN v.escalated=TRUE THEN '退款超时' ELSE '退款待处理' END
                  WHEN r.status<>'SUCCESS' AND (d.id IS NOT NULL OR c.id IS NOT NULL OR x.refund_id IS NOT NULL) THEN '退款未成功却已记账'
                  WHEN r.status='SUCCESS' AND (p.status<>'SUCCESS' OR p.order_id<>r.order_id OR a.refund_id IS NULL)
                       THEN '退款与订单不符'
                  WHEN r.status='SUCCESS' AND ((s.payment_id IS NOT NULL AND x.refund_id IS NULL)
                       OR x.driver_amount+x.platform_amount<>r.amount
                       OR sums.reversed<>ROUND(sums.refunded*COALESCE(s.platform_rate,0)/100,2)) THEN '退款分账不符'
                  WHEN r.status='SUCCESS' AND (d.id IS NULL OR d.delta<>-COALESCE(x.driver_amount,r.amount)) THEN '司机扣回不符'
                  WHEN r.status='SUCCESS' AND p.channel='BALANCE' AND (c.id IS NULL OR c.delta<>r.amount)
                       THEN '乘客退款到账不符'
                  WHEN sums.occupied>p.amount THEN '退款超额'
                  ELSE NULL END AS issue
            FROM money_refunds r JOIN money_payments p ON p.id=r.payment_id
            LEFT JOIN money_refund_reviews v ON v.refund_id=r.id
            LEFT JOIN money_payment_splits s ON s.payment_id=p.id
            LEFT JOIN money_refund_splits x ON x.refund_id=r.id
            LEFT JOIN (
                SELECT m.payment_id,SUM(m.amount) AS occupied,
                       SUM(CASE WHEN m.status='SUCCESS' THEN m.amount ELSE 0 END) AS refunded,
                       SUM(CASE WHEN m.status='SUCCESS' THEN COALESCE(n.platform_amount,0) ELSE 0 END) AS reversed
                FROM money_refunds m LEFT JOIN money_refund_splits n ON n.refund_id=m.id
                WHERE m.status IN ('PENDING','SUCCESS') GROUP BY m.payment_id
            ) sums ON sums.payment_id=p.id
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
