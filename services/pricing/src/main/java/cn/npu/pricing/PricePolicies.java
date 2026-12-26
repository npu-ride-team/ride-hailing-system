package cn.npu.pricing;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.pricing.Fares.CODE;
import static cn.npu.pricing.Fares.Fee;
import static cn.npu.pricing.Fares.RateInput;
import static cn.npu.pricing.Fares.Rule;
import static cn.npu.pricing.PricingError.check;

/** Optional city/vehicle tariff workflow. Published rates are immutable even after withdrawal. */
@Service
class PricePolicies {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final RowMapper<Rule> RULE = (r, n) -> new Rule(r.getString("id"), r.getString("city_code"),
        r.getString("vehicle_type"), r.getInt("rule_version"), r.getLong("base_fen"), r.getLong("included_meters"),
        r.getLong("per_km_fen"), r.getLong("per_minute_fen"));
    private static final String HISTORY = """
        SELECT p.*, r.rule_version FROM pricing_policy p LEFT JOIN pricing_rule r ON r.id=p.id
        """;
    private static final String EFFECTIVE = """
        FROM pricing_rule r LEFT JOIN pricing_policy p ON p.id=r.id
        WHERE r.city_code=? AND (p.id IS NULL OR (p.state='PUBLISHED' AND p.effective_at<=?))
        """;
    private final JdbcTemplate db;
    private final CityRegistry cities;
    private final Clock clock;
    private final boolean independentReview;

    @Bean
    static Clock pricingClock() {
        return Clock.systemUTC();
    }

    PricePolicies(JdbcTemplate db, CityRegistry cities, Clock clock,
        @Value("${D_POLICY_INDEPENDENT_REVIEW:false}") boolean independentReview) {
        this.db = db;
        this.cities = cities;
        this.clock = clock;
        this.independentReview = independentReview;
    }

    record Schedule(@NotNull @Min(0) @Max(23) Integer nightStart, @NotNull @Min(0) @Max(23) Integer nightEnd,
        @NotNull @Min(0) @Max(99999) Long nightFen, @NotNull @Size(max = 64) List<@NotNull LocalDate> holidayDates,
        @NotNull @Min(0) @Max(99999) Long holidayFen) {
        void validate() {
            check(nightFen == 0 || !nightStart.equals(nightEnd), 400, "夜间起止小时不能相同");
            check(holidayFen == 0 || !holidayDates.isEmpty(), 400, "请提供加价日期");
            check(holidayDates.stream().allMatch(d -> d.getYear() >= 2000 && d.getYear() <= 9999), 400, "节假日日期无效");
        }

        Supplement at(Instant at) {
            var local = at.atZone(ZONE);
            int hour = local.getHour();
            boolean night =
                nightStart < nightEnd ? hour >= nightStart && hour < nightEnd : hour >= nightStart || hour < nightEnd;
            return new Supplement(night ? nightFen : 0, holidayDates.contains(local.toLocalDate()) ? holidayFen : 0);
        }
    }

    record Supplement(long nightFen, long holidayFen) {
        Fee apply(Fee fare) {
            long extra = nightFen + holidayFen;
            return new Fee(fare.baseFen() + extra, fare.distanceFen(), fare.timeFen(), fare.amountFen() + extra);
        }
    }

    record Applied(Rule rule, Supplement supplement, boolean managed) {
        Fee calculate(long meters, long seconds) {
            return supplement.apply(rule.calculate(meters, seconds));
        }
    }

    record Draft(@NotNull @Valid RateInput rate, @NotNull @Valid Schedule schedule, Instant effectiveAt) {
    }

    record Policy(String id, Draft draft, String state, Integer ruleVersion, long createdBy, Instant createdAt,
        Long approvedBy, Instant approvedAt, Long publishedBy, Instant publishedAt, Long withdrawnBy,
        Instant withdrawnAt) {
    }

    record Trial(@NotNull @Valid Draft candidate, @NotNull Instant at,
        @NotNull @Min(1) @Max(1000000) Long distanceMeters, @NotNull @Min(0) @Max(604800) Long durationSeconds) {
    }

    record Comparison(int currentVersion, Fee current, Fee proposed, Supplement supplements, long changeFen) {
    }

    private static Schedule schedule(ResultSet row) throws SQLException {
        String dates = row.getString("holiday_dates");
        return new Schedule(row.getInt("night_start"), row.getInt("night_end"), row.getLong("night_fen"),
            dates.isEmpty() ? List.of() : Arrays.stream(dates.split(",")).map(LocalDate::parse).toList(),
            row.getLong("holiday_fen"));
    }

    private static Instant time(ResultSet row, String column) throws SQLException {
        Long value = row.getObject(column, Long.class);
        return value == null ? null : Instant.ofEpochMilli(value);
    }

    private static final RowMapper<Policy> POLICY = (row, n) -> {
        var rate = new RateInput(row.getString("city_code"), row.getString("vehicle_type"), row.getLong("base_fen"),
            row.getLong("included_meters"), row.getLong("per_km_fen"), row.getLong("per_minute_fen"));
        return new Policy(row.getString("id"), new Draft(rate, schedule(row), time(row, "effective_at")),
            row.getString("state"), row.getObject("rule_version", Integer.class), row.getLong("created_by"),
            time(row, "created_at"), row.getObject("approved_by", Long.class), time(row, "approved_at"),
            row.getObject("published_by", Long.class), time(row, "published_at"),
            row.getObject("withdrawn_by", Long.class), time(row, "withdrawn_at"));
    };

    List<Policy> list(String city, String vehicle, int page) {
        check(page >= 0 && page < 1000000, 400, "页码无效");
        return db.query(HISTORY + """
            WHERE p.city_code=? AND p.vehicle_type=?
            ORDER BY p.created_at DESC,p.id LIMIT 20 OFFSET ?
            """, POLICY, city, vehicle, page * 20);
    }

    record Version(Rule rate, Schedule schedule, Instant effectiveAt, String state) {
    }

    record Versions(List<Version> items, boolean hasMore) {
    }

    // Admins can compare immutable snapshots, including scheduled or withdrawn publications.
    // Public history and quoting still use EFFECTIVE and never read this view.
    Versions versions(String city, String vehicle, int page) {
        check(city.matches(CODE) && vehicle.matches(CODE), 400, "城市或车型编码无效");
        check(page >= 0 && page < 1000000, 400, "页码无效");
        int size = 10;
        Instant now = clock.instant();
        var rows = db.query("""
            SELECT r.*,p.state,p.effective_at,p.night_start,p.night_end,p.night_fen,p.holiday_dates,p.holiday_fen
            FROM pricing_rule r LEFT JOIN pricing_policy p ON p.id=r.id
            WHERE r.city_code=? AND r.vehicle_type=?
            ORDER BY r.rule_version DESC LIMIT ? OFFSET ?
            """, (row, n) -> {
            Instant at = time(row, "effective_at");
            String state = "WITHDRAWN".equals(row.getString("state")) ? "WITHDRAWN"
                : at != null && at.isAfter(now) ? "SCHEDULED" : "PUBLISHED";
            Schedule extras = row.getString("holiday_dates") == null ? null : schedule(row);
            return new Version(RULE.mapRow(row, n), extras, at, state);
        }, city, vehicle, size + 1, page * size);
        return new Versions(rows.stream().limit(size).toList(), rows.size() > size);
    }

    private Policy find(String id, boolean lock) {
        var rows = db.query(HISTORY + " WHERE p.id=?" + (lock ? " FOR UPDATE" : ""), POLICY, id);
        check(!rows.isEmpty(), 404, "价格方案不存在");
        return rows.get(0);
    }

    @Transactional
    public Policy draft(Draft draft, long author) {
        var r = draft.rate();
        var s = draft.schedule();
        s.validate();
        cities.get(r.cityCode(), true).requireOpen();
        long now = clock.millis();
        Long at = null;
        if (draft.effectiveAt() != null) {
            check(draft.effectiveAt().isBefore(Instant.parse("9999-12-31T00:00:00Z"))
                && draft.effectiveAt().isAfter(Instant.ofEpochMilli(now)), 400, "定时生效时间应晚于当前时刻");
            at = draft.effectiveAt().toEpochMilli();
        }
        String id = UUID.randomUUID().toString();
        db.update("""
            INSERT INTO pricing_policy(id,city_code,vehicle_type,base_fen,included_meters,per_km_fen,
                per_minute_fen,night_start,night_end,night_fen,holiday_dates,holiday_fen,effective_at,state,
                created_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'DRAFT',?,?)
            """, id, r.cityCode(), r.vehicleType(), r.baseFen(), r.includedMeters(), r.perKmFen(), r.perMinuteFen(),
            s.nightStart(), s.nightEnd(), s.nightFen(),
            s.holidayDates().stream().distinct().sorted().map(Object::toString).collect(Collectors.joining(",")),
            s.holidayFen(), at, author, now);
        return find(id, false);
    }

    enum Action {
        APPROVE, PUBLISH, WITHDRAW
    }

    @Transactional
    public Policy change(String id, Action action, long actor) {
        Policy item = find(id, true);
        RateInput rate = item.draft().rate();
        long now = clock.millis();
        switch (action) {
            case APPROVE -> {
                check("DRAFT".equals(item.state()), 409, "只能审核草稿");
                check(!independentReview || item.createdBy() != actor, 403, "需要另一位管理员审核");
                db.update("UPDATE pricing_policy SET state='APPROVED',approved_by=?,approved_at=? WHERE id=?", actor,
                    now, id);
            }
            case PUBLISH -> {
                check("APPROVED".equals(item.state()), 409, "只能发布已审核的方案");
                cities.get(rate.cityCode(), true).requireOpen();
                now = clock.millis();
                Instant requested = item.draft().effectiveAt();
                long at = requested == null ? now : requested.toEpochMilli();
                check(at >= now, 409, "已错过定时生效时间，请重新提交");
                // Keep publication order and effective order aligned. Equal instants use the higher version.
                Long last = db.queryForObject("""
                    SELECT MAX(effective_at) FROM pricing_policy
                    WHERE city_code=? AND vehicle_type=? AND state='PUBLISHED'
                    """, Long.class, rate.cityCode(), rate.vehicleType());
                check(last == null || at >= last, 409, "不能早于已排期版本，请先撤回后续方案");
                insertRule(id, rate);
                db.update("""
                    UPDATE pricing_policy SET state='PUBLISHED',effective_at=?,published_by=?,published_at=? WHERE id=?
                    """, at, actor, now, id);
            }
            case WITHDRAW -> {
                check(!"WITHDRAWN".equals(item.state()), 409, "该方案已撤回");
                cities.get(rate.cityCode(), true);
                db.update("UPDATE pricing_policy SET state='WITHDRAWN',withdrawn_by=?,withdrawn_at=? WHERE id=?", actor,
                    now, id);
            }
        }
        return find(id, false);
    }

    // Preserve the original quick-publish endpoint for cities without a managed publication.
    Rule immediate(RateInput rate) {
        cities.get(rate.cityCode(), true);
        var managed = db.queryForList("""
            SELECT id FROM pricing_policy WHERE city_code=? AND vehicle_type=? AND published_at IS NOT NULL LIMIT 1
            """, String.class, rate.cityCode(), rate.vehicleType());
        check(managed.isEmpty(), 409, "该车型已启用审批，请通过调价方案发布");
        return insertRule(UUID.randomUUID().toString(), rate);
    }

    private Rule insertRule(String id, RateInput r) {
        int version = db.queryForObject("""
            SELECT COALESCE(MAX(rule_version),0)+1 FROM pricing_rule WHERE city_code=? AND vehicle_type=?
            """, Integer.class, r.cityCode(), r.vehicleType());
        db.update(
            """
                INSERT INTO pricing_rule(id,city_code,vehicle_type,rule_version,base_fen,included_meters,per_km_fen,per_minute_fen)
                VALUES (?,?,?,?,?,?,?,?)
                """,
            id, r.cityCode(), r.vehicleType(), version, r.baseFen(), r.includedMeters(), r.perKmFen(),
            r.perMinuteFen());
        return new Rule(id, r.cityCode(), r.vehicleType(), version, r.baseFen(), r.includedMeters(), r.perKmFen(),
            r.perMinuteFen());
    }

    List<Rule> history(String city, int page, int size) {
        return db.query("SELECT r.* " + EFFECTIVE + " ORDER BY r.rule_version DESC,r.vehicle_type LIMIT ? OFFSET ?",
            RULE, city, clock.millis(), size, page * size);
    }

    Applied active(String city, String vehicle, Instant at) {
        var rates = db.query("""
            SELECT r.*,p.night_start,p.night_end,p.night_fen,p.holiday_dates,p.holiday_fen
            """ + EFFECTIVE + " AND r.vehicle_type=? ORDER BY r.rule_version DESC LIMIT 1", (r, n) -> {
            Rule rule = RULE.mapRow(r, n);
            if (r.getString("holiday_dates") == null) {
                return new Applied(rule, new Supplement(0, 0), false);
            }
            return new Applied(rule, schedule(r).at(at), true);
        }, city, at.toEpochMilli(), vehicle);
        check(!rates.isEmpty(), 404, "该城市车型没有生效的价格规则");
        return rates.get(0);
    }

    Comparison simulate(Trial trial) {
        var draft = trial.candidate();
        draft.schedule().validate();
        check(trial.at().isAfter(Instant.EPOCH) && trial.at().isBefore(Instant.parse("9999-12-31T00:00:00Z")), 400,
            "试算时刻无效");
        var r = draft.rate();
        var current = active(r.cityCode(), r.vehicleType(), trial.at());
        var before = current.calculate(trial.distanceMeters(), trial.durationSeconds());
        var proposed = new Rule("trial", r.cityCode(), r.vehicleType(), 0, r.baseFen(), r.includedMeters(),
            r.perKmFen(), r.perMinuteFen());
        var extra = draft.schedule().at(trial.at());
        var after = extra.apply(proposed.calculate(trial.distanceMeters(), trial.durationSeconds()));
        return new Comparison(current.rule().ruleVersion(), before, after, extra,
            after.amountFen() - before.amountFen());
    }
}
