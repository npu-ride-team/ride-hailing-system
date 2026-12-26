package cn.npu.pricing;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.npu.pricing.Fares.City;
import static cn.npu.pricing.Fares.CityInfo;
import static cn.npu.pricing.Fares.Document;
import static cn.npu.pricing.Fares.Fee;
import static cn.npu.pricing.Fares.QuoteInput;
import static cn.npu.pricing.Fares.RateInput;
import static cn.npu.pricing.Fares.Rule;
import static cn.npu.pricing.PricingError.check;

@Service
@DependsOn("pricingSchema")
class Pricing {
    private static final String QUOTE_SELECT = """
        SELECT q.*, r.city_code,r.vehicle_type,r.rule_version,s.night_fen,s.holiday_fen
        FROM pricing_quote q JOIN pricing_rule r ON r.id=q.rule_id
        LEFT JOIN pricing_quote_supplement s ON s.quote_id=q.id WHERE q.id=?
        """;
    private static final String BILL_SELECT = """
        SELECT b.*,q.route_id,q.passenger_id,r.city_code,r.vehicle_type,r.rule_version,s.night_fen,s.holiday_fen
        FROM pricing_bill b JOIN pricing_quote q ON q.id=b.quote_id JOIN pricing_rule r ON r.id=q.rule_id
        LEFT JOIN pricing_quote_supplement s ON s.quote_id=q.id
        WHERE b.order_id=?
        """;
    private final JdbcTemplate db;
    private final Peers peers;
    private final CityRegistry registry;
    private final PricePolicies policies;
    private final Clock clock;
    private final long quoteSeconds;
    private final TransactionTemplate writes;

    Pricing(JdbcTemplate db, Peers peers, CityRegistry registry, PricePolicies policies, Clock clock,
        @Value("${d.quote-seconds}") long quoteSeconds, TransactionTemplate writes) {
        this.db = db;
        this.peers = peers;
        this.registry = registry;
        this.policies = policies;
        this.clock = clock;
        if (quoteSeconds <= 0 || quoteSeconds > 86400) {
            throw new IllegalArgumentException("Invalid quote validity");
        }
        this.quoteSeconds = quoteSeconds;
        this.writes = writes;
    }

    private static <T> T first(List<T> items, String message) {
        check(!items.isEmpty(), 404, message);
        return items.get(0);
    }

    private static void pageBounds(int page, int size) {
        check(page >= 0 && page < 1000000 && size >= 1 && size <= 100, 400, "分页参数无效");
    }

    List<CityInfo> cities(boolean admin, int page, int size, String sort) {
        return cities(admin, page, size, sort, "");
    }

    List<CityInfo> cities(boolean admin, int page, int size, String sort, String search) {
        pageBounds(page, size);
        check(search.length() <= 60, 400, "搜索内容不能超过60个字符");
        return registry.list(admin, page, size, sort, search.strip());
    }

    public City updateCity(City city) {
        return registry.save(city);
    }

    List<Rule> rules(String city, int page, int size) {
        pageBounds(page, size);
        return policies.history(city, page, size);
    }

    @Transactional
    public Rule publish(RateInput input) {
        return policies.immediate(input);
    }

    public Document quote(long passenger, QuoteInput input) {
        registry.get(input.cityCode(), false).requireOpen();
        Peers.Route route = peers.route(input.routeId());
        check(input.cityCode().equals(route.cityCode()), 409, "路线城市与报价城市不符");
        return writes.execute(status -> storeQuote(passenger, input, route));
    }

    private Document storeQuote(long passenger, QuoteInput input, Peers.Route route) {
        registry.get(input.cityCode(), true).requireOpen();
        Instant now = clock.instant();
        var rate = policies.active(input.cityCode(), input.vehicleType(), now);
        Fee fee = rate.calculate(route.distanceMeters(), route.durationSeconds());
        String id = UUID.randomUUID().toString();
        db.update(
            """
                INSERT INTO pricing_quote(id,passenger_id,route_id,rule_id,distance_meters,duration_seconds,base_fen,distance_fen,
                                         time_fen,amount_fen,expires_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """,
            id, passenger, route.routeId(), rate.rule().id(), route.distanceMeters(), route.durationSeconds(),
            fee.baseFen(), fee.distanceFen(), fee.timeFen(), fee.amountFen(),
            now.plusSeconds(quoteSeconds).toEpochMilli());
        if (rate.managed()) {
            db.update("""
                INSERT INTO pricing_quote_supplement(quote_id,priced_at,night_fen,holiday_fen) VALUES (?,?,?,?)
                """, id, now.toEpochMilli(), rate.supplement().nightFen(), rate.supplement().holidayFen());
        }
        return findQuote(id);
    }

    Document findQuote(String id) {
        return first(db.query(QUOTE_SELECT, (r, n) -> document(r, false), id), "报价不存在");
    }

    Document usableQuote(String id) {
        Document quote = findQuote(id);
        check(clock.instant().isBefore(quote.expiresAt()), 409, "报价已过期");
        registry.get(quote.cityCode(), false).requireOpen();
        return quote;
    }

    /**
     * Caller retains the guard until A has committed or aborted its order. Stop-city fails closed across process
     * failures.
     */
    @Transactional
    public Document claim(String id, long orderId) {
        Document quote = findQuote(id);
        var city = registry.get(quote.cityCode(), true);
        check(!"DISABLED".equals(city.status()), 409, "城市已停用");
        var billed = db.queryForList("SELECT order_id FROM pricing_bill WHERE quote_id=? FOR UPDATE", Long.class, id);
        if (!billed.isEmpty()) {
            check(billed.get(0) == orderId, 409, "报价已经出账");
            return quote;
        }
        var bound =
            db.queryForList("SELECT order_id FROM pricing_order_binding WHERE quote_id=? FOR UPDATE", Long.class, id);
        if (!bound.isEmpty()) {
            check(bound.get(0) == orderId, 409, "报价已用于其他订单");
            return quote;
        }
        var active =
            db.queryForList("SELECT order_id FROM pricing_booking_guard WHERE quote_id=? FOR UPDATE", Long.class, id);
        if (!active.isEmpty()) {
            check(active.get(0) == orderId, 409, "报价正被其他订单使用");
            return quote;
        }
        city.requireOpen();
        check(clock.instant().isBefore(quote.expiresAt()), 409, "报价已过期");
        db.update("INSERT INTO pricing_booking_guard(quote_id,order_id,city_code) VALUES (?,?,?)", id, orderId,
            quote.cityCode());
        return quote;
    }

    @Transactional
    public void release(String id, long orderId, boolean aborted) {
        Document quote = findQuote(id);
        registry.get(quote.cityCode(), true);
        int deleted = db.update("DELETE FROM pricing_booking_guard WHERE quote_id=? AND order_id=?", id, orderId);
        if (deleted == 1 && !aborted) {
            db.update("INSERT INTO pricing_order_binding(quote_id,order_id) VALUES (?,?)", id, orderId);
        }
    }

    public Document settle(long orderId, Peers.Identity actor) {
        Peers.Order order = peers.order(orderId);
        if (actor != null) {
            check(
                "ADMIN".equals(actor.role()) || ("DRIVER".equals(actor.role()) && actor.id().equals(order.driverId())),
                403, "只能结算本人承接的订单");
        }
        check(order.quoteId() != null, 409, "订单缺少报价依据");
        Document previous = previousBill(orderId, order.quoteId(), false);
        if (previous != null) {
            return previous;
        }
        check(Set.of("FINISHED", "PAYMENT_REQUESTED").contains(String.valueOf(order.status())), 409, "行程尚未结束");
        Document quote = findQuote(order.quoteId());
        check(order.passengerId() == quote.passengerId() && quote.cityCode().equals(order.cityCode()), 409, "报价与订单不匹配");
        Peers.Route actual = peers.measurement(orderId);
        check(quote.cityCode().equals(actual.cityCode()), 409, "行程测量城市不符");
        return writes.execute(status -> storeBill(orderId, quote, actual));
    }

    private Document previousBill(long orderId, String quoteId, boolean lock) {
        var rows = db.query(lock ? BILL_SELECT + " FOR UPDATE" : BILL_SELECT, (r, n) -> document(r, true), orderId);
        if (rows.isEmpty()) {
            return null;
        }
        Document existing = rows.get(0);
        check(existing.quoteId().equals(quoteId), 409, "订单已按其他报价结算");
        return existing;
    }

    private Document storeBill(long orderId, Document quote, Peers.Route actual) {
        String ruleId =
            first(db.queryForList("SELECT rule_id FROM pricing_quote WHERE id=? FOR UPDATE", String.class, quote.id()),
                "报价不存在");
        var binding =
            db.queryForList("SELECT order_id FROM pricing_order_binding WHERE quote_id=?", Long.class, quote.id());
        check(binding.isEmpty() || binding.get(0) == orderId, 409, "报价仅适用于原订单");
        Document previous = previousBill(orderId, quote.id(), true);
        if (previous != null) {
            return previous;
        }
        Rule rule = db.queryForObject("SELECT * FROM pricing_rule WHERE id=?", PricePolicies.RULE, ruleId);
        var extra = new PricePolicies.Supplement(quote.nightFen(), quote.holidayFen());
        Fee fee = extra.apply(rule.calculate(actual.distanceMeters(), actual.durationSeconds()));
        check(fee.baseFen() == quote.baseFen(), 409, "报价附加费快照不一致，无法结算");
        db.update("""
            INSERT INTO pricing_bill(id,order_id,quote_id,measurement_ref,distance_meters,duration_seconds,
                base_fen,distance_fen,time_fen,amount_fen) VALUES (?,?,?,?,?,?,?,?,?,?)
            """, UUID.randomUUID().toString(), orderId, quote.id(), actual.measurementRef(), actual.distanceMeters(),
            actual.durationSeconds(), fee.baseFen(), fee.distanceFen(), fee.timeFen(), fee.amountFen());
        return bill(orderId);
    }

    Document bill(long orderId) {
        return first(db.query(BILL_SELECT, (r, n) -> document(r, true), orderId), "账单尚未生成");
    }

    Document visibleBill(long orderId, Peers.Identity user) {
        Peers.Order order = peers.order(orderId);
        check(
            "ADMIN".equals(user.role()) || user.id().equals(order.driverId()) || user.id().equals(order.passengerId()),
            403, "无权查看此账单");
        return bill(orderId);
    }

    private static Document document(ResultSet r, boolean bill) throws SQLException {
        String id = r.getString("id");
        return new Document(id, bill ? r.getString("quote_id") : id, bill ? r.getLong("order_id") : null,
            r.getLong("passenger_id"), r.getString("route_id"), bill ? r.getString("measurement_ref") : null,
            r.getString("city_code"), r.getString("vehicle_type"), r.getInt("rule_version"),
            r.getLong("distance_meters"), r.getLong("duration_seconds"), r.getLong("base_fen"),
            r.getLong("distance_fen"), r.getLong("time_fen"), r.getLong("amount_fen"),
            bill ? null : Instant.ofEpochMilli(r.getLong("expires_at")), r.getLong("night_fen"),
            r.getLong("holiday_fen"));
    }
}
