package cn.npu.ride.integration;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.service.WorkStatusService;
import com.rh.web3.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Timestamp;
import java.time.Instant;
import cn.npu.ride.FundsIncome;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 司机今日统计聚合（service-catalog §6.6 {@code GET /api/bill/statistics}）。
 *
 * <p>口径：在线时长由 C 自算；今日接单数取 A 的 {@code accept} 事件（含后续已取消，另列
 * {@code cancelledCount} 供核对）；今日收入取 D 的 {@code money_ledger} INCOME 事实（元转分），
 * 本接口不重算金额。</p>
 */
@RestController
public class DriverStatisticsController {

    private final JdbcTemplate db;
    private final WorkStatusService workStatusService;

    public DriverStatisticsController(JdbcTemplate db, WorkStatusService workStatusService) {
        this.db = db;
        this.workStatusService = workStatusService;
    }

    @GetMapping("/api/bill/statistics")
    public ApiResponse<Map<String, Object>> statistics(AuthContext auth) {
        if (!auth.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可查看今日统计");
        }
        long driverId;
        try {
            driverId = Long.parseLong(auth.userId());
        } catch (NumberFormatException ex) {
            throw new BizException(ErrorCode.INVALID_PARAM, "身份信息不合法");
        }

        Instant now = Instant.now();
        var date = now.atZone(Times.ZONE).toLocalDate();
        var start = Timestamp.from(Times.startOfDay(date));
        var end = Timestamp.from(now);
        var income = FundsIncome.today(db,driverId,now);
        Long orderCount = db.queryForObject("""
                SELECT COUNT(DISTINCT order_id) FROM ride_events
                WHERE actor_id = ? AND action = 'accept'
                  AND created_at>=? AND created_at<=?
                """, Long.class, driverId,start,end);
        Long cancelledCount = db.queryForObject("""
                SELECT COUNT(DISTINCT e.order_id) FROM ride_events e
                JOIN ride_orders o ON o.id = e.order_id
                WHERE e.actor_id = ? AND e.action = 'accept'
                  AND e.created_at>=? AND e.created_at<=?
                  AND o.status = 'CANCELLED'
                """, Long.class, driverId,start,end);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("date", date.toString());
        data.put("todayIncomeFen", income.income().movePointRight(2).longValueExact());
        data.put("todayRefundFen", income.refunds().movePointRight(2).longValueExact());
        data.put("todayNetFen", income.net().movePointRight(2).longValueExact());
        data.put("todayOrderCount", orderCount == null ? 0L : orderCount);
        data.put("cancelledCount", cancelledCount == null ? 0L : cancelledCount);
        data.put("onlineSeconds", workStatusService.onlineSecondsToday(auth.userId(),now));
        return ApiResponse.ok(data);
    }
}
