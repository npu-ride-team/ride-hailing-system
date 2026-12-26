package com.rh.common.cache;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class RedisGateTest {
    private final AtomicLong nanos = new AtomicLong();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final RedisGate gate = new RedisGate(metrics, Duration.ofSeconds(5), nanos::get);
    private static final String QUERY = "geo.query";

    private void disconnect() {
        assertEquals("fallback", gate.execute(QUERY, () -> {
            throw new IllegalStateException();
        }, "fallback"));
    }

    @Test
    void onlyOneProbeAndLateRepliesCannotCloseTheCircuit() throws Exception {
        assertEquals("UNKNOWN", gate.snapshot().status());
        assertTrue(gate.execute(QUERY, () -> true, false));
        assertEquals("UP", gate.snapshot().status());
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var earlier = pool.submit(() -> gate.execute(QUERY, () -> pause(entered, resume), "skipped"));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            disconnect();
            resume.countDown();
            assertEquals("ok", earlier.get(3, TimeUnit.SECONDS));
            assertEquals("OPEN", gate.snapshot().status());
            assertEquals(5000, gate.snapshot().retryAfterMs());
            nanos.addAndGet(Duration.ofSeconds(5).toNanos());
            var checking = new CountDownLatch(1);
            var finish = new CountDownLatch(1);
            var probe = pool.submit(() -> gate.execute(QUERY, () -> pause(checking, finish), "skipped"));
            assertTrue(checking.await(3, TimeUnit.SECONDS));
            try {
                assertEquals("HALF_OPEN", gate.snapshot().status());
                for (int i = 0; i < 100; i++) {
                    assertEquals("skipped", gate.execute(QUERY, () -> fail("重复探测"), "skipped"));
                }
            } finally {
                finish.countDown();
            }
            assertEquals("ok", probe.get(3, TimeUnit.SECONDS));
        }
        assertEquals(new RedisGate.Snapshot("UP", 1, 100, 1, 0), gate.snapshot());
        assertEquals(100, metrics.counter("ride.redis.operations", "operation", QUERY, "result", "skipped").count());
    }

    @Test
    void failedProbeStartsANewCooldown() {
        disconnect();
        nanos.addAndGet(Duration.ofSeconds(6).toNanos());
        disconnect();
        nanos.addAndGet(Duration.ofSeconds(4).toNanos());
        assertFalse(gate.execute(QUERY, () -> true, false));
        assertEquals(new RedisGate.Snapshot("OPEN", 2, 1, 0, 1000), gate.snapshot());
    }

    private static String pause(CountDownLatch entered, CountDownLatch resume) {
        entered.countDown();
        try {
            assertTrue(resume.await(5, TimeUnit.SECONDS));
            return "ok";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
