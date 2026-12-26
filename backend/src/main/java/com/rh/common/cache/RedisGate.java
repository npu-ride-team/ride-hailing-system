package com.rh.common.cache;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.core.instrument.MeterRegistry;

/** 调度与地图的可选 Redis 缓存共用一次故障冷却。禁止用于认证、资金锁等必须成功的操作。 */
@Component
public final class RedisGate {
    private static final Logger LOG = LoggerFactory.getLogger(RedisGate.class);

    private enum Status {
        UNKNOWN, UP, OPEN, HALF_OPEN
    }

    private record Window(Status status, long retryAt) {
    }

    public record Snapshot(String status, long failures, long skipped, long recoveries, long retryAfterMs) {
    }

    private final AtomicReference<Window> state = new AtomicReference<>(new Window(Status.UNKNOWN, 0));
    private final AtomicLong failures = new AtomicLong();
    private final AtomicLong skipped = new AtomicLong();
    private final AtomicLong recoveries = new AtomicLong();
    private final MeterRegistry metrics;
    private final long cooldown;
    private final LongSupplier clock;

    @Autowired
    public RedisGate(MeterRegistry metrics, @Value("${rh.cache.redis-cooldown:5s}") Duration cooldown) {
        this(metrics, cooldown, System::nanoTime);
    }

    RedisGate(MeterRegistry metrics, Duration cooldown, LongSupplier clock) {
        if (cooldown.isZero() || cooldown.isNegative()) {
            throw new IllegalArgumentException("Redis 冷却期应大于零");
        }
        this.metrics = metrics;
        this.cooldown = cooldown.toNanos();
        this.clock = clock;
    }

    /** operation 仅传常量，禁止以订单、司机或位置作为指标标签。 */
    public <T> T execute(String operation, Supplier<T> action, T fallback) {
        Window permit = acquire();
        if (permit == null) {
            skipped.incrementAndGet();
            count(operation, "skipped");
            return fallback;
        }
        T value;
        try {
            value = action.get();
        } catch (RuntimeException ex) {
            failures.incrementAndGet();
            if (state.compareAndSet(permit, new Window(Status.OPEN, clock.getAsLong() + cooldown))) {
                LOG.warn("Redis 暂时降级 operation={} type={} retryMs={}", operation, ex.getClass().getSimpleName(),
                    Duration.ofNanos(cooldown).toMillis());
            }
            count(operation, "error");
            return fallback;
        }
        if (permit.status != Status.UP && state.compareAndSet(permit, new Window(Status.UP, 0))
            && permit.status == Status.HALF_OPEN) {
            recoveries.incrementAndGet();
            LOG.info("Redis 请求恢复 operation={}", operation);
        }
        count(operation, "success");
        return value;
    }

    private Window acquire() {
        Window current = state.get();
        if (current.status == Status.HALF_OPEN) {
            return null;
        }
        if (current.status != Status.OPEN) {
            return current;
        }
        if (clock.getAsLong() - current.retryAt < 0) {
            return null;
        }
        // 只允许一个真实请求探测恢复。其余请求继续走原有的降级逻辑。
        Window probe = new Window(Status.HALF_OPEN, 0);
        return state.compareAndSet(current, probe) ? probe : null;
    }

    private void count(String operation, String result) {
        metrics.counter("ride.redis.operations", "operation", operation, "result", result).increment();
    }

    public Snapshot snapshot() {
        Window current = state.get();
        long wait = current.status == Status.OPEN ? Math.max(0L, current.retryAt - clock.getAsLong()) : 0L;
        return new Snapshot(current.status.name(), failures.get(), skipped.get(), recoveries.get(),
            Duration.ofNanos(wait).toMillis());
    }

    /** 仅在数据库提交成功后更新派生索引。非事务调用直接执行。 */
    public static void afterCommit(Runnable update) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
            && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    update.run();
                }
            });
        } else {
            update.run();
        }
    }
}
