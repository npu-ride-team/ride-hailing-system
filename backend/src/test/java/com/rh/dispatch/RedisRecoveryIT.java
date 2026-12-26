package com.rh.dispatch;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.cache.RedisGate;
import com.rh.common.time.Times;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.port.QualificationView;
import com.rh.dispatch.domain.service.CandidateFilter;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.dispatch.infra.redis.DriverGeoIndex;
import com.rh.dispatch.infra.redis.PushThrottle;
import com.rh.dispatch.infra.redis.SeqGuard;
import com.rh.map.infra.cache.CacheStore;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** 显式运行的本地故障演练。自行创建和停止临时 Redis，禁止传入任何外部服务地址。 */
class RedisRecoveryIT {
    @TempDir
    Path directory;
    private Process child;

    private void start(String executable, LettuceConnectionFactory factory) throws Exception {
        child = new ProcessBuilder(executable, "redis.conf").directory(directory.toFile()).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(directory.resolve("redis.log").toFile())).start();
        for (int i = 0; i < 80 && child.isAlive(); i++) {
            try (var conn = factory.getConnection()) {
                if ("PONG".equals(conn.ping())) {
                    return;
                }
            } catch (RuntimeException starting) {
                Thread.sleep(80);
            }
        }
        fail("临时 Redis 未就绪，请核对可执行文件和版本");
    }

    private void stop() throws InterruptedException {
        if (child == null || !child.isAlive()) {
            return;
        }
        child.destroyForcibly();
        assertTrue(child.waitFor(10, TimeUnit.SECONDS));
    }

    private int unusedLocalPort() throws IOException {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    @Test
    void isolatedRedisOutageAndRecovery() throws Exception {
        String executable = System.getenv("RIDE_REDIS_TEST_EXECUTABLE");
        assertNotNull(executable, "请指定本机测试用 redis-server 的绝对路径");
        assertTrue(Path.of(executable).isAbsolute() && Files.isRegularFile(Path.of(executable)));
        int port = unusedLocalPort();
        String nonce = UUID.randomUUID().toString();
        Files.writeString(directory.resolve("redis.conf"), """
            bind 127.0.0.1
            port %d
            protected-mode yes
            requirepass %s
            save ""
            appendonly no
            """.formatted(port, nonce));

        var config = new RedisStandaloneConfiguration("127.0.0.1", port);
        config.setPassword(nonce);
        var timeout = Duration.ofMillis(450);
        var options = ClientOptions.builder().socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS).build();
        var factory = new LettuceConnectionFactory(config,
            LettuceClientConfiguration.builder().commandTimeout(timeout).clientOptions(options).build());
        factory.afterPropertiesSet();
        var metrics = new SimpleMeterRegistry();
        try {
            start(executable, factory);
            var redis = new StringRedisTemplate(factory);
            var gate = new RedisGate(metrics, Duration.ofSeconds(2));
            var properties = new DispatchProperties();
            properties.setCandidateLimit(1);
            var geo = new DriverGeoIndex(redis, gate, properties);
            var cache = new CacheStore(redis, gate, metrics);
            var seq = new SeqGuard(redis, gate);
            var push = new PushThrottle(redis, gate);
            var source = new DriverManagerDataSource(
                "jdbc:h2:mem:geo_" + nonce + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
            new ResourceDatabasePopulator(new ClassPathResource("schema-c.sql")).execute(source);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            var jdbc = new JdbcTemplate(source);
            var work = new WorkStatusRepository(jdbc, new ObjectMapper());
            var filter = new CandidateFilter(work,
                id -> Optional.of(
                    new QualificationView(id, "APPROVED", false, "car", "test", "E", Set.of("E"), Set.of("XIAN"), 1)),
                geo, properties, metrics,
                code -> Optional.of(new com.rh.dispatch.domain.port.OpenCityView(code, "西安", true, "1", Set.of("E"))));
            Instant now = Instant.now();
            var stamp = Times.toDb(now);
            jdbc.update("""
                INSERT INTO t_driver_work_status(driver_id,work_status,operating_city_codes,
                    last_lng,last_lat,last_fix_at,created_at,updated_at)
                VALUES ('one','ONLINE','["XIAN"]',108.9401,34.34,?,?,?),
                       ('two','ONLINE','["XIAN"]',108.9410,34.34,?,?,?)
                """, stamp, stamp, stamp, stamp, stamp, stamp);

            assertTrue(cache.get("map:route:test").isEmpty());
            cache.put("map:route:test", "route", Duration.ofSeconds(40));
            assertEquals("route", cache.get("map:route:test").orElseThrow());
            assertTrue(redis.getExpire("map:route:test") > 0);
            assertTrue(push.acquire("o1", 1500));
            assertFalse(push.acquire("o1", 1500));
            tx.executeWithoutResult(s -> {
                geo.add("XIAN", "ghost", 108.94, 34.34, now);
                seq.remember("one", 88, Duration.ofSeconds(60));
                s.setRollbackOnly();
            });
            assertTrue(geo.nearby("XIAN", 108.94, 34.34, 1000, 10).isEmpty());
            assertEquals(0, seq.lastSeq("one"));
            tx.executeWithoutResult(s -> {
                geo.add("XIAN", "two", 108.941, 34.34, now);
                geo.add("XIAN", "one", 108.9401, 34.34, now);
                seq.remember("one", 2, Duration.ofSeconds(60));
            });
            seq.remember("one", 1, Duration.ofSeconds(60));
            geo.add("XIAN", "one", 109.5, 34.34, now.minusSeconds(1));
            assertEquals(2, seq.lastSeq("one"));
            assertEquals(List.of("one", "two"), geo.nearby("XIAN", 108.94, 34.34, 1000, 10));
            assertTrue(redis.getExpire("geo:drivers:XIAN") > 0);
            assertEquals("one", filter.find("XIAN", 108.94, 34.34, "E").getFirst().driverId());
            // 最近的一位已有邀请。即使 GEO 限制为 1，也必须找到下一位合格司机。
            jdbc.update("""
                INSERT INTO t_dispatch_task(attempt_id,order_id,driver_id,passenger_id,city_code,
                    status,pickup_lng,pickup_lat,expires_at,created_at,updated_at)
                VALUES ('a','o','one','p','XIAN','PUSHED',108.94,34.34,?,?,?)
                """, Times.toDb(now.plusSeconds(45)), stamp, stamp);
            assertEquals("two", filter.find("XIAN", 108.94, 34.34, "E").getFirst().driverId());
            geo.remove("XIAN", "one");
            assertEquals(List.of("two"), geo.nearby("XIAN", 108.94, 34.34, 1000, 10));
            assertEquals("UP", gate.snapshot().status());
            assertEquals(0, gate.snapshot().failures());

            stop();
            assertEquals("two", filter.find("XIAN", 108.94, 34.34, "E").getFirst().driverId());
            assertEquals("OPEN", gate.snapshot().status());
            for (int i = 0; i < 100; i++) {
                assertTrue(cache.get("map:route:test").isEmpty());
            }
            assertEquals(1, gate.snapshot().failures());
            assertTrue(gate.snapshot().skipped() >= 100);
            System.out.println("REDIS_OUTAGE " + gate.snapshot());

            start(executable, factory);
            Thread.sleep(gate.snapshot().retryAfterMs() + 50);
            assertEquals("two", filter.find("XIAN", 108.94, 34.34, "E").getFirst().driverId());
            assertEquals("UP", gate.snapshot().status());
            assertEquals(1, gate.snapshot().recoveries());
            assertEquals(List.of("two"), geo.nearby("XIAN", 108.94, 34.34, 1000, 10));
            assertEquals("two", filter.find("XIAN", 108.94, 34.34, "E").getFirst().driverId());
            double db = metrics.counter("ride.dispatch.candidates", "source", "database").count();
            double hits = metrics.counter("ride.dispatch.candidates", "source", "geo").count();
            assertEquals(3, db);
            assertEquals(2, hits);
            assertEquals(1, metrics.counter("ride.map.cache", "result", "hit").count());
            assertEquals(1, metrics.counter("ride.map.cache", "result", "miss").count());
            System.out.println("REDIS_RECOVERED " + gate.snapshot() + " geo=" + hits + " db=" + db);
        } finally {
            metrics.close();
            try {
                factory.destroy();
            } finally {
                stop();
            }
        }
    }
}
