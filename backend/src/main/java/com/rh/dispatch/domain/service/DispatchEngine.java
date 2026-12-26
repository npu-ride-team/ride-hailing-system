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
import com.rh.dispatch.domain.port.OrderPort;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 派单引擎（用例 02-003 接单/拒单、02-006 通知）。
 *
 * <p>每次匹配最多 maxRounds 轮，按同城司机接驾距离从近到远派单，主动拒单不再打扰，漏接冷却后可补派。</p>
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
            Integer ttlSeconds) {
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
    private final OrderPort orderPort;

    public DispatchEngine(DispatchTaskRepository taskRepository, CandidateFilter candidateFilter,
                          OutboxService outboxService, WorkStatusService workStatusService,
                          DispatchProperties properties, OrderPort orderPort) {
        this.taskRepository = taskRepository;
        this.candidateFilter = candidateFilter;
        this.outboxService = outboxService;
        this.workStatusService = workStatusService;
        this.properties = properties;
        this.orderPort = orderPort;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CreateResult createTask(CreateCommand command) {
        validate(command);
        if (!taskRepository.lockWaitingOrder(command.orderId(), command.passengerId())) {
            throw new BizException(ErrorCode.ORDER_STATE_CONFLICT, "订单已取消、已接单或不存在");
        }

        var existing = taskRepository.findActiveByOrderId(command.orderId());
        if (existing.isPresent()) {
            log.info("派单任务已存在，幂等返回 orderId={} attemptId={}",
                    command.orderId(), existing.get().attemptId());
            return new CreateResult(existing.get(), 0, true);
        }

        return nextRound(command, 1).orElseThrow(() -> BizException.withData(ErrorCode.NO_DRIVER_AVAILABLE,
                "当前城市暂无可用司机，请稍后再试", Map.of("cityCode", command.cityCode())));
    }

    @org.springframework.transaction.annotation.Transactional
    public void claim(CreateCommand c,String driver) {
        validate(c);
        if(!taskRepository.lockWaitingOrder(c.orderId(),c.passengerId()) || taskRepository.windowExpired(c.orderId()))
            throw new BizException(ErrorCode.ORDER_STATE_CONFLICT,"接单窗口已关闭");
        var active=taskRepository.findActiveByOrderId(c.orderId());
        if(active.isPresent() && active.get().driverId().equals(driver)) return;
        String type=taskRepository.requiredVehicleType(c.orderId());
        if(active.isPresent() || !candidateFilter.lockCandidate(driver,c.cityCode(),type)
                || taskRepository.findPushedForDriver(driver).isPresent())
            throw new BizException(ErrorCode.ORDER_STATE_CONFLICT,"派单已变化，请刷新大厅或更新定位");
        var chosen=candidateFilter.claimed(driver,c.pickupLng(),c.pickupLat(),type);
        offer(c,1,chosen,1).orElseThrow(()->new BizException(ErrorCode.ORDER_STATE_CONFLICT,"接单失败"));
    }

    private Optional<CreateResult> nextRound(CreateCommand command, int round) {
        if (round > properties.getMaxRounds() || taskRepository.windowExpired(command.orderId())) return Optional.empty();
        Set<String> tried = new HashSet<>(taskRepository.triedDrivers(command.orderId()));
        String vehicleType = taskRepository.requiredVehicleType(command.orderId());
        if (taskRepository.isLegacyPlaceholder(command.passengerId())) return Optional.empty();
        // 只有实际发出的邀请才占一轮。整批候选都被占用时，按距离继续查下一批。
        while (true) {
            var candidates = candidateFilter.find(command.cityCode(), command.pickupLng(), command.pickupLat(),
                    vehicleType, tried);
            for (var candidate : candidates) {
                // 候选排序与占用之间可能有另一单先行。只在本次匹配跳过，不能记为司机拒单。
                if (candidateFilter.lockCandidate(candidate.driverId(), command.cityCode(), vehicleType)
                        && taskRepository.findPushedForDriver(candidate.driverId()).isEmpty()) {
                    return offer(command, round, candidate, candidates.size());
                }
                tried.add(candidate.driverId());
            }
            if (candidates.size() < properties.getCandidateLimit()
                    || taskRepository.windowExpired(command.orderId())) return Optional.empty();
        }
    }

    private Optional<CreateResult> offer(CreateCommand command, int round, CandidateFilter.Candidate chosen,
                                         int candidateCount) {
        int ttl = command.ttlSeconds() == null || command.ttlSeconds() <= 0
                ? properties.getTaskTtlSeconds() : command.ttlSeconds();
        Instant now = Instant.now();
        Instant expiresAt = now.plus(ttl, ChronoUnit.SECONDS);

        DispatchTask task = new DispatchTask(
                0L,
                Ulid.newId("at"),
                command.orderId(),
                round,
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
            return Optional.of(new CreateResult(concurrent, 0, true));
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
        return Optional.of(new CreateResult(task, candidateCount, false));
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
                if (updated == 0 && active.status() != TaskStatus.ACCEPTED) {
                    throw new BizException(ErrorCode.ORDER_STATE_CONFLICT, "派单状态已更新，请刷新后重试");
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

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RejectResult reject(String driverId, String attemptId, String reasonCode) {
        if (reasonCode != null && reasonCode.length() > 64) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "reasonCode", "拒单原因不能超过64个字符");
        }
        DispatchTask task = taskRepository.findByAttemptId(attemptId)
                .orElseThrow(() -> new BizException(ErrorCode.TASK_NOT_FOUND));

        if (!task.driverId().equals(driverId)) {
            throw new BizException(ErrorCode.RESOURCE_NOT_OWNED, "无权操作他人的派单任务");
        }
        return closeAndReassign(task, reasonCode);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void expire(DispatchTask task) {
        if (!task.expiresAt().isAfter(Instant.now())) closeAndReassign(task, "TIMEOUT");
    }

    private RejectResult closeAndReassign(DispatchTask task, String reason) {
        RejectResult closed = new RejectResult(false, null, true);
        if (task.status() != TaskStatus.PUSHED
                || !taskRepository.lockWaitingOrder(task.orderId(), task.passengerId())) return closed;
        Instant now = Instant.now();
        TaskStatus target = task.expiresAt().isAfter(now) ? TaskStatus.REJECTED : TaskStatus.EXPIRED;
        if (taskRepository.transition(task.id(), TaskStatus.PUSHED, target, task.version(), now, reason) == 0)
            return closed;
        // 无可用下一人也是已成功处理的拒单，不能让异常回滚已失效的旧任务。
        var command = new CreateCommand(task.orderId(), null, task.cityCode(), task.passengerId(),
                task.pickupLng(), task.pickupLat(), task.pickupAddress(), task.destLng(), task.destLat(),
                task.destAddress(), task.distanceMeters(), task.durationSeconds(), task.estimatedAmountFen(),
                null);
        var next = nextRound(command, task.round() + 1);
        if (next.isPresent()) return new RejectResult(true, next.get().task().attemptId(), false);
        orderPort.recordNoDriverAvailable(task.orderId());
        return closed;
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
