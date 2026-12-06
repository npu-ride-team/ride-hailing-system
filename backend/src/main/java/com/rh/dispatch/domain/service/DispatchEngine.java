package com.rh.dispatch.domain.service;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.common.id.Ulid;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.event.OutboxService;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.LngLat;
import com.rh.dispatch.domain.model.TaskStatus;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 派单引擎（用例 02-003 接单/拒单、02-006 通知）。
 *
 * <p>Phase 1 只做"单轮单播"：候选按距离排序取最优一位，30s 无响应即过期。拒单重派、
 * 多轮半径递增在 Phase 3 打开（{@link #reassign} 预留）。</p>
 *
 * <p>三个不变量：</p>
 * <ol>
 *   <li>同一订单同一时刻只有一个有效任务（{@code UNIQUE(order_id, active_flag)}）；</li>
 *   <li>建单与推送解耦：任务落库 + outbox 同事务提交，推送失败靠 relay 重试；</li>
 *   <li>接单成功与否由 A 决定，C 只在收到 A 的回调后改本地状态。</li>
 * </ol>
 */
@Service
public class DispatchEngine {

    private static final Logger log = LoggerFactory.getLogger(DispatchEngine.class);

    public record CreateCommand(
            String orderId,
            Long bizVersion,
            String cityCode,
            String passengerId,
            double pickupLng,
            double pickupLat,
            String pickupAddress,
            Double destLng,
            Double destLat,
            String destAddress,
            Integer distanceMeters,
            Integer durationSeconds,
            Long estimatedAmountFen,
            Integer ttlSeconds,
            String preferredDriverId) {
    }

    public record CreateResult(DispatchTask task, int candidateCount, boolean replayed) {
    }

    public record RejectResult(boolean reassigned, String nextAttemptId, boolean closed) {
    }

    private final DispatchTaskRepository taskRepository;
    private final CandidateFilter candidateFilter;
    private final OutboxService outboxService;
    private final WorkStatusService workStatusService;
    private final DispatchProperties properties;

    public DispatchEngine(DispatchTaskRepository taskRepository, CandidateFilter candidateFilter,
                          OutboxService outboxService, WorkStatusService workStatusService,
                          DispatchProperties properties) {
        this.taskRepository = taskRepository;
        this.candidateFilter = candidateFilter;
        this.outboxService = outboxService;
        this.workStatusService = workStatusService;
        this.properties = properties;
    }

    @Transactional
    public CreateResult createTask(CreateCommand command) {
        validate(command);

        var existing = taskRepository.findActiveByOrderId(command.orderId());
        if (existing.isPresent()) {
            log.info("派单任务已存在，幂等返回 orderId={} attemptId={}",
                    command.orderId(), existing.get().attemptId());
            return new CreateResult(existing.get(), 0, true);
        }

        List<CandidateFilter.Candidate> candidates =
                candidateFilter.find(command.cityCode(), command.pickupLng(), command.pickupLat());
        if (candidates.isEmpty()) {
            log.info("无可用司机 orderId={} city={}", command.orderId(), command.cityCode());
            throw BizException.withData(ErrorCode.NO_DRIVER_AVAILABLE,
                    "当前城市暂无可用司机，请稍后再试",
                    Map.of("cityCode", command.cityCode()));
        }

        CandidateFilter.Candidate chosen = candidates.get(0);
        if (command.preferredDriverId() != null && !command.preferredDriverId().isBlank()) {
            // 仅开发演示造单使用：把订单派给发起人造单的司机，避免同城还有其他在线司机时
            // 演示者看不到自己的派单弹窗。生产调用不传该字段，仍按距离选择。
            chosen = candidates.stream()
                    .filter(candidate -> command.preferredDriverId().equals(candidate.driverId()))
                    .findFirst()
                    .orElse(chosen);
        }
        int ttl = command.ttlSeconds() == null || command.ttlSeconds() <= 0
                ? properties.getTaskTtlSeconds() : command.ttlSeconds();
        Instant now = Instant.now();
        Instant expiresAt = now.plus(ttl, ChronoUnit.SECONDS);

        DispatchTask task = new DispatchTask(
                0L,
                Ulid.newId("at"),
                command.orderId(),
                1,
                chosen.driverId(),
                command.passengerId(),
                command.cityCode(),
                TaskStatus.PUSHED,
                command.pickupLng(),
                command.pickupLat(),
                command.pickupAddress(),
                command.destLng(),
                command.destLat(),
                command.destAddress(),
                command.distanceMeters(),
                command.durationSeconds(),
                command.estimatedAmountFen(),
                expiresAt,
                now,
                null,
                null,
                0L,
                now);

        long id;
        try {
            id = taskRepository.insert(task);
        } catch (DuplicateKeyException ex) {
            // 并发建单：另一个请求已经落库，返回既有任务（幂等）
            DispatchTask concurrent = taskRepository.findActiveByOrderId(command.orderId())
                    .orElseThrow(() -> ex);
            return new CreateResult(concurrent, 0, true);
        }

        task = new DispatchTask(id, task.attemptId(), task.orderId(), task.round(), task.driverId(),
                task.passengerId(), task.cityCode(), task.status(), task.pickupLng(), task.pickupLat(),
                task.pickupAddress(), task.destLng(), task.destLat(), task.destAddress(),
                task.distanceMeters(), task.durationSeconds(), task.estimatedAmountFen(),
                task.expiresAt(), task.pushedAt(), null, null, 0L, task.createdAt());

        outboxService.recordPush("ORDER_PUSH", command.orderId(), command.bizVersion(),
                List.of(Map.of("userId", chosen.driverId(), "role", "DRIVER")),
                orderPushPayload(task, chosen.distanceMeters()));

        log.info("派单任务创建 orderId={} attemptId={} driverId={} distance={} expiresAt={}",
                command.orderId(), task.attemptId(), chosen.driverId(), chosen.distanceMeters(), expiresAt);
        return new CreateResult(task, candidates.size(), false);
    }

    private Map<String, Object> orderPushPayload(DispatchTask task, int distanceToPickup) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attemptId", task.attemptId());
        payload.put("orderId", task.orderId());
        payload.put("round", task.round());
        payload.put("expiresAt", com.rh.common.time.Times.rfc3339(task.expiresAt()));
        payload.put("origin", point(task.pickupLng(), task.pickupLat(), task.pickupAddress()));
        if (task.destLng() != null && task.destLat() != null) {
            payload.put("dest", point(task.destLng(), task.destLat(), task.destAddress()));
        }
        payload.put("distanceMeters", task.distanceMeters());
        payload.put("durationSeconds", task.durationSeconds());
        payload.put("estimatedAmountFen", task.estimatedAmountFen());
        payload.put("pickupDistanceMeters", distanceToPickup);
        return payload;
    }

    private Map<String, Object> point(double lng, double lat, String address) {
        Map<String, Object> point = new LinkedHashMap<>();
        point.put("lng", GeoMath.coord(lng));
        point.put("lat", GeoMath.coord(lat));
        if (address != null) {
            point.put("address", address);
        }
        return point;
    }

    /**
     * A 通知停派或确认接单（IF-07 的撤销侧，G1）。
     *
     * @param reason ACCEPTED / CANCELLED / ADMIN / COMPLETED
     */
    @Transactional
    public void handleOrderCallback(String orderId, String reason) {
        String normalized = reason == null ? "CANCELLED" : reason.toUpperCase();
        DispatchTask active = taskRepository.findActiveByOrderId(orderId).orElse(null);
        if (active == null) {
            log.info("回调时无有效派单任务，忽略 orderId={} reason={}", orderId, normalized);
            return;
        }

        switch (normalized) {
            case "ACCEPTED" -> {
                int updated = taskRepository.transition(active.id(), TaskStatus.PUSHED, TaskStatus.ACCEPTED,
                        active.version(), Instant.now(), null);
                if (updated == 0) {
                    // 任务可能已被并发置为 ACCEPTED：仍然需要把司机置 BUSY
                    log.info("任务转 ACCEPTED 未命中（可能已处理）orderId={} attemptId={}",
                            orderId, active.attemptId());
                }
                workStatusService.markBusy(active.driverId(), orderId);
                log.info("派单已确认接单 orderId={} driverId={}", orderId, active.driverId());
            }
            case "COMPLETED" -> {
                // 到达终点即结束行程服务：关闭派单任务并把司机释放回可接单态。
                // 收款/支付留在后台，不占用司机运力。
                taskRepository.closeActiveByOrderId(orderId, TaskStatus.ACCEPTED, "COMPLETED");
                workStatusService.releaseToOnline(active.driverId(), orderId);
                log.info("订单到达终点，关闭任务并释放司机 orderId={} driverId={}", orderId, active.driverId());
            }
            default -> {
                taskRepository.closeActiveByOrderId(orderId, TaskStatus.CANCELLED, normalized);
                workStatusService.releaseToOnline(active.driverId(), orderId);
                log.info("派单已撤销 orderId={} driverId={} reason={}", orderId, active.driverId(), normalized);
            }
        }
    }

    @Transactional
    public RejectResult reject(String driverId, String attemptId, String reasonCode) {
        DispatchTask task = taskRepository.findByAttemptId(attemptId)
                .orElseThrow(() -> new BizException(ErrorCode.TASK_NOT_FOUND));

        if (!task.driverId().equals(driverId)) {
            throw new BizException(ErrorCode.RESOURCE_NOT_OWNED, "无权操作他人的派单任务");
        }
        if (task.status() == TaskStatus.REJECTED) {
            return new RejectResult(false, null, true);
        }
        if (task.status() != TaskStatus.PUSHED) {
            // 已过期/已取消/已接单：告知前端任务已关闭，不再重复处理
            return new RejectResult(false, null, true);
        }

        int updated = taskRepository.transition(task.id(), TaskStatus.PUSHED, TaskStatus.REJECTED,
                task.version(), Instant.now(), reasonCode);
        if (updated == 0) {
            throw new BizException(ErrorCode.TASK_ALREADY_HANDLED);
        }

        // Phase 1：不做自动重派（reassign 在 Phase 3 打开），订单由 A 侧决定后续处理
        log.info("司机拒单 driverId={} attemptId={} orderId={} reason={}",
                driverId, attemptId, task.orderId(), reasonCode);
        return new RejectResult(false, null, true);
    }

    /** Phase 3 预留：同订单下一轮派单（半径递增、候选排除已拒司机）。 */
    protected void reassign(DispatchTask rejected) {
        log.info("重派逻辑尚未启用（Phase 3）orderId={} round={}", rejected.orderId(), rejected.round());
    }

    private void validate(CreateCommand command) {
        if (command.orderId() == null || command.orderId().isBlank()) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "orderId", "orderId 不能为空");
        }
        if (command.cityCode() == null || command.cityCode().isBlank()) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "cityCode", "cityCode 不能为空");
        }
        if (!GeoMath.isValidLngLat(command.pickupLng(), command.pickupLat())) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "pickupLng", "上车点坐标不合法");
        }
    }

    public LngLat pickupOf(DispatchTask task) {
        return new LngLat(task.pickupLng(), task.pickupLat());
    }
}
