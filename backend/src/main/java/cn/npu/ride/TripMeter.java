package cn.npu.ride;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rh.common.geo.GeoMath;
import com.rh.common.time.Times;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.model.LocationFix;
import com.rh.dispatch.infra.persistence.LocationRepository;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;

import static cn.npu.ride.ApiError.require;

/** 在订单动作事务内锚定上车点、封存有效轨迹摘要，金额仅由建单时的规则计算。 */
@Service
public class TripMeter {
    private final JdbcTemplate db;
    private final WorkStatusRepository work;
    private final LocationRepository locations;
    private final ObjectProvider<PricingService> pricing;
    private final DispatchProperties settings;
    private final OrderJournal journal;

    public TripMeter(JdbcTemplate db, WorkStatusRepository work, LocationRepository locations,
        ObjectProvider<PricingService> pricing, DispatchProperties settings, OrderJournal journal) {
        this.db = db;
        this.work = work;
        this.locations = locations;
        this.pricing = pricing;
        this.settings = settings;
        this.journal = journal;
    }

    public record Reading(String startedAt, String endedAt, BigDecimal distanceKm, BigDecimal durationMinutes,
        BigDecimal amount, int ruleVersion, int samples, long distanceMeters, long durationSeconds, long firstSeq,
        long lastSeq) {
    }

    private Map<String, Object> binding(long id) {
        return db.queryForList("""
            SELECT o.driver_id, o.origin_lng, o.origin_lat, o.dest_lng, o.dest_lat, f.quote_id,
                   sim.order_id AS simulation_id, r.* FROM ride_orders o
            JOIN fare_order_quotes f ON f.order_id=o.id
            JOIN fare_quotes q ON q.id=f.quote_id JOIN fare_rules r ON r.id=q.rule_id
            LEFT JOIN ride_simulations sim ON sim.order_id=o.id
            WHERE o.id=?
            """, id).stream().findFirst().orElse(null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void start(long id) {
        var rule = binding(id);
        if (rule == null) {
            return;
        } // 历史无报价单沿用原流程
        String driver = rule.get("driver_id").toString();
        work.lock(driver);
        var fix = locations.findLastByDriver(driver).orElseThrow(() -> new ApiError.Failure(409, "缺少上车定位"));
        require(LocationFix.usable(fix.accuracyM()), 409, "上车定位精度不足");
        open(id, rule, fix, Instant.now());
    }

    private void open(long id, Map<String, Object> rule, LocationFix fix, Instant start) {
        db.update("""
            INSERT INTO ride_trip_meter(order_id,driver_id,rule_id,start_seq,start_lng,start_lat,started_ms)
            VALUES(?,?,?,?,?,?,?)
            """, id, rule.get("driver_id"), rule.get("id"), fix.seq(), fix.lng(), fix.lat(), start.toEpochMilli());
    }

    private Instant eventTime(long id, Object driver, String action) {
        var rows = db.queryForList("""
            SELECT created_at FROM ride_events WHERE order_id=? AND actor_id=? AND action=?
            """, Timestamp.class, id, driver, action);
        require(rows.size() == 1, 409, "上下车事件缺失或重复，请联系管理员人工核对");
        return rows.getFirst().toInstant();
    }

    private boolean nearby(LocationFix fix, Map<String, Object> rule, String prefix) {
        return rule.get(prefix + "_lng") instanceof Number lng && rule.get(prefix + "_lat") instanceof Number lat
            && GeoMath.distanceMetersRounded(fix.lng(), fix.lat(), lng.doubleValue(), lat.doubleValue()) <= settings
                .getArrivalRadiusMeters();
    }

    // 旧版没有计量表。只选本订单、承接司机、服务器接收时间在事件窗口内的真实轨迹。
    private void restoreAnchor(long id, Map<String, Object> rule, Instant end, boolean completed) {
        Instant start = eventTime(id, rule.get("driver_id"), "start");
        require(!start.isAfter(end) && !end.isAfter(Instant.now()), 409, "行程时间不符，请联系管理员人工核对");
        var points = db.query("""
            SELECT driver_id,seq,lng,lat,accuracy_m,received_at FROM t_driver_location
            WHERE driver_id=? AND order_id=? AND received_at BETWEEN ? AND ?
              AND (accuracy_m IS NULL OR accuracy_m BETWEEN 0 AND ?) ORDER BY seq
            """,
            (rs, n) -> new LocationFix(rs.getString("driver_id"), Long.toString(id), null, rs.getDouble("lng"),
                rs.getDouble("lat"), rs.getObject("accuracy_m", Integer.class),
                Times.fromDb(rs.getObject("received_at", LocalDateTime.class)), rs.getLong("seq")),
            rule.get("driver_id").toString(), Long.toString(id), Times.toDb(start), Times.toDb(end),
            LocationFix.MAX_ACCURACY_METERS);
        require(!points.isEmpty(), 409, "缺少行程轨迹，请联系管理员人工核对");
        var first = points.getFirst();
        var last = points.getLast();
        if (completed) {
            int age = settings.getLocationMaxAgeSeconds();
            require(points.size() >= 2 && nearby(first, rule, "origin") && nearby(last, rule, "dest")
                && !first.collectedAt().isAfter(start.plusSeconds(age))
                && !last.collectedAt().isBefore(end.minusSeconds(age)), 409, "缺少可核验的上下车轨迹，请联系管理员人工核对");
            Instant prior = start;
            for (var point : points) {
                require(GeoMath.isValidLngLat(point.lng(), point.lat()) && !point.collectedAt().isBefore(prior), 409,
                    "轨迹时间或位置异常，请联系管理员人工核对");
                prior = point.collectedAt();
            }
        }
        open(id, rule, first, start);
    }

    /** 只恢复原版已送达但尚未结算的报价单。订单行锁串行化司机与管理员的重试。 */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Reading recoverFinished(long id, AuthService.User actor) {
        var orders = db.queryForList("SELECT status,driver_id FROM ride_orders WHERE id=? FOR UPDATE", id);
        require(!orders.isEmpty(), 404, "订单不存在");
        var order = orders.getFirst();
        require(
            "ADMIN".equals(actor.role()) || ("DRIVER".equals(actor.role())
                && order.get("driver_id") instanceof Number owner && owner.longValue() == actor.id()),
            403, "只有承接司机或管理员可恢复账单");
        var rule = binding(id);
        require(rule != null && rule.get("driver_id") != null, 409, "缺少原报价或司机，请联系管理员人工核对");
        if (!db.queryForList("SELECT id FROM fare_bills WHERE order_id=?", id).isEmpty()) {
            require(
                !db.queryForList("SELECT order_id FROM ride_trip_meter WHERE order_id=? AND ended_ms IS NOT NULL", id)
                    .isEmpty(),
                409, "账单已存在，不能重新计费");
            return read(id);
        }
        require("FINISHED".equals(order.get("status")), 409, "仅已送达且未结算的订单可恢复账单");
        require(db.queryForList("SELECT order_id FROM ride_trip_meter WHERE order_id=?", id).isEmpty(), 409,
            "存在未核对的计量记录，请联系管理员人工核对");
        var end = eventTime(id, rule.get("driver_id"), "finish");
        restoreAnchor(id, rule, end, true);
        var result = freeze(id, actor, rule, end.toEpochMilli());
        journal.record(id, actor.id(), "meter-recovered", "FINISHED", "按原上下车事件和服务端轨迹恢复账单");
        return result;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void finish(long id, AuthService.User actor) {
        var rule = binding(id);
        if (rule == null) {
            return;
        }
        work.lock(rule.get("driver_id").toString());
        var now = Instant.now();
        if (db.queryForList("SELECT order_id FROM ride_trip_meter WHERE order_id=?", id).isEmpty()) {
            restoreAnchor(id, rule, now, false);
        }
        long end = now.toEpochMilli();
        if ("ADMIN".equals(actor.role())) {
            // 中止时司机可能已失联。只计到最后一条可核实定位，无后续点就按上车时刻封存。
            var anchor = db.queryForMap("SELECT started_ms,start_seq FROM ride_trip_meter WHERE order_id=?", id);
            long start = ((Number)anchor.get("started_ms")).longValue();
            var last = db.query("""
                SELECT received_at FROM t_driver_location WHERE driver_id=? AND order_id=? AND seq>?
                AND received_at BETWEEN ? AND ? AND (accuracy_m IS NULL OR accuracy_m BETWEEN 0 AND ?)
                ORDER BY received_at DESC LIMIT 1
                """, (rs, n) -> Times.fromDb(rs.getObject(1, LocalDateTime.class)), rule.get("driver_id").toString(),
                Long.toString(id), anchor.get("start_seq"), Times.toDb(Instant.ofEpochMilli(start)), Times.toDb(now),
                LocationFix.MAX_ACCURACY_METERS);
            end = last.isEmpty() ? start : last.getFirst().toEpochMilli();
        }
        freeze(id, actor, rule, end);
    }

    private Reading freeze(long id, AuthService.User actor, Map<String, Object> rule, long end) {
        var reading = measure(id, rule, end);
        require(db.update("""
            UPDATE ride_trip_meter SET ended_ms=?,end_seq=?,sample_count=?,distance_m=?,duration_seconds=?,amount=?
            WHERE order_id=? AND ended_ms IS NULL
            """, end, reading.lastSeq(), reading.samples(), reading.distanceMeters(), reading.durationSeconds(),
            reading.amount(), id) == 1, 409, "该行程已停止计费");
        pricing.getObject().settle(actor, id, rule.get("quote_id").toString(), reading.distanceKm(),
            reading.durationMinutes());
        return reading;
    }

    public Reading read(long id) {
        var rule = binding(id);
        require(rule != null, 404, "本单没有计价规则");
        var reading = measure(id, rule, 0);
        if (reading.endedAt() == null) {
            long now = System.currentTimeMillis(), bucket = now / 15000;
            try {
                db.update("""
                    INSERT INTO ride_meter_samples(order_id,sample_bucket,at_ms,meters,amount)
                    SELECT ?,?,?,?,? WHERE NOT EXISTS (
                      SELECT 1 FROM ride_meter_samples WHERE order_id=? AND sample_bucket=?)
                    """, id, bucket, now, reading.distanceMeters(), reading.amount(), id, bucket);
            } catch (org.springframework.dao.DuplicateKeyException concurrentRead) {
                // 同一个时间段只保留司乘任一方读取的首份快照。
            }
        }
        return reading;
    }

    private Reading measure(long id, Map<String, Object> rule, long finish) {
        var rows = db.queryForList("SELECT * FROM ride_trip_meter WHERE order_id=? AND rule_id=?", id, rule.get("id"));
        require(!rows.isEmpty(), 404, "当前行程尚未开始计费");
        var row = rows.get(0);
        long start = ((Number)row.get("started_ms")).longValue();
        long first = ((Number)row.get("start_seq")).longValue();
        long last, meters, seconds;
        int samples;
        long end = finish;
        if (row.get("ended_ms") instanceof Number frozen) {
            end = frozen.longValue();
            seconds = ((Number)row.get("duration_seconds")).longValue();
            meters = ((Number)row.get("distance_m")).longValue();
            samples = ((Number)row.get("sample_count")).intValue();
            last = ((Number)row.get("end_seq")).longValue();
        } else {
            long now = end == 0 ? Instant.now().toEpochMilli() : end;
            seconds = Math.max(0, now - start) / 1000;
            var track = new Track(first, new Sample(((Number)row.get("start_lng")).doubleValue(),
                ((Number)row.get("start_lat")).doubleValue(), 0, start), rule.get("simulation_id") == null);
            db.query("""
                SELECT seq,lng,lat,accuracy_m,collected_at FROM t_driver_location
                WHERE driver_id=? AND order_id=? AND seq>?
                AND received_at BETWEEN ? AND ?
                AND (accuracy_m IS NULL OR accuracy_m BETWEEN 0 AND ?) ORDER BY seq
                """, rs -> {
                track.append(rs.getLong("seq"),
                    new Sample(rs.getDouble("lng"), rs.getDouble("lat"), rs.getInt("accuracy_m"),
                        Times.fromDb(rs.getObject("collected_at", LocalDateTime.class)).toEpochMilli()));
            }, rule.get("driver_id").toString(), Long.toString(id), first, Times.toDb(Instant.ofEpochMilli(start)),
                Times.toDb(Instant.ofEpochMilli(now)), LocationFix.MAX_ACCURACY_METERS);
            samples = track.samples;
            last = track.seq;
            meters = track.meters(now, end != 0);
        }
        var km = BigDecimal.valueOf(meters, 3).setScale(2, RoundingMode.HALF_UP);
        var minutes = BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
        var amount =
            row.get("amount") instanceof BigDecimal saved ? saved : PricingService.calculate(rule, km, minutes);
        return new Reading(Times.rfc3339(Instant.ofEpochMilli(start)),
            end == 0 ? null : Times.rfc3339(Instant.ofEpochMilli(end)), km, minutes, amount,
            ((Number)rule.get("version")).intValue(), samples, meters, seconds, first, last);
    }

    private record Sample(double lng, double lat, int accuracy, long at) {
        double distanceTo(Sample point) {
            return GeoMath.distanceMeters(lng, lat, point.lng, point.lat);
        }
    }

    private static final class Track {
        // 仅过滤短时间内跳远、下一点立即回到原处的孤立点。原始轨迹和采样序号始终保留。
        private static final long JUMP_WINDOW_MS = 5_000;
        private static final int JUMP_METERS = 300;
        private static final int RETURN_METERS = 60;
        private final boolean checkJumps;
        private long seq;
        private int samples = 1;
        private double distance;
        private Sample anchor, previous, pending;

        private Track(long seq, Sample origin, boolean checkJumps) {
            this.seq = seq;
            anchor = previous = origin;
            this.checkJumps = checkJumps;
        }

        private void append(long seq, Sample next) {
            samples++;
            this.seq = seq;
            if (pending != null) {
                if (!rapid(pending, next) || previous.distanceTo(next) > RETURN_METERS) {
                    accept(pending);
                }
                pending = null;
            }
            if (checkJumps && rapid(previous, next) && previous.distanceTo(next) >= JUMP_METERS) {
                pending = next;
            } else {
                accept(next);
            }
        }

        private static boolean rapid(Sample from, Sample to) {
            return to.at >= from.at && to.at - from.at <= JUMP_WINDOW_MS;
        }

        private void accept(Sample next) {
            previous = next;
            double segment = anchor.distanceTo(next);
            // 小于定位误差的移动不累计，也不移动锚点，避免静止时持续加费。
            if (segment >= Math.max(5, next.accuracy)) {
                distance += segment;
                anchor = next;
            }
        }

        private long meters(long now, boolean finished) {
            // 结单时保留只有一次远距离上报的真实末点。模拟行程可以在几秒内跑完全程。
            if (pending != null && (finished || now - pending.at > JUMP_WINDOW_MS)) {
                accept(pending);
            }
            return Math.round(distance);
        }
    }
}
