package cn.npu.ride;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 仅向测试进程的回环端口发请求。报告只含计时、状态和环境摘要，不保存请求头、正文或密码。 */
final class LoadProbe implements AutoCloseable {
    record Response(int status, String code, String message, JsonNode data, long nanos) {
        boolean ok() {
            return status == 200 && "0".equals(code);
        }

        String label() {
            return status + "/" + code;
        }

        JsonNode requireOk() {
            assertTrue(ok(), "Unexpected HTTP result: " + label());
            return data;
        }
    }

    private record Sample(String scenario, int round, int concurrency, int status, String code,
        boolean expectedRejection, boolean failed, long micros) {
    }

    private final int width;
    private final ExecutorService pool;
    private final ObjectMapper json;
    private final String origin;
    private final List<Sample> samples = new ArrayList<>();
    private final HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
        .connectTimeout(Duration.ofSeconds(3)).version(HttpClient.Version.HTTP_1_1).build();

    LoadProbe(int port, int width, ObjectMapper json) {
        this.width = width;
        this.pool = Executors.newFixedThreadPool(width);
        this.json = json;
        this.origin = "http://127.0.0.1:" + port + "/api/";
    }

    HttpRequest request(String method, String route, String token, Map<String, ?> body) throws IOException {
        var builder = HttpRequest.newBuilder(URI.create(origin + route)).timeout(Duration.ofSeconds(15))
            .header("Authorization", token).header("Content-Type", "application/json");
        if ("order/add".equals(route)) {
            builder.header("Idempotency-Key", body.get("quoteId").toString());
        }
        return builder.method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
    }

    Response send(HttpRequest request) throws InterruptedException {
        long start = System.nanoTime();
        try {
            var result = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            long elapsed = System.nanoTime() - start;
            JsonNode value = json.readTree(result.body());
            if (value == null || !value.isObject()) {
                return new Response(result.statusCode(), "INVALID_JSON", "", null, elapsed);
            }
            return new Response(result.statusCode(), value.path("code").asText("0"), value.path("message").asText(),
                value.has("data") ? value.get("data") : value, elapsed);
        } catch (IOException failure) {
            return new Response(0, failure.getClass().getSimpleName(), "", null, System.nanoTime() - start);
        }
    }

    /** 每波请求先全部就位再放行。只有约定的拒绝和成功数量同时匹配才通过。 */
    List<Response> race(String name, int round, List<HttpRequest> calls, int successes, Predicate<Response> rejection)
        throws Exception {
        int size = calls.size();
        assertTrue(size >= 2 && size <= width);
        var ready = new CountDownLatch(size);
        var gate = new CountDownLatch(1);
        var futures = new ArrayList<Future<Response>>();
        for (HttpRequest call : calls) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                if (!gate.await(10, TimeUnit.SECONDS)) {
                    throw new TimeoutException("batch start");
                }
                return send(call);
            }));
        }
        try {
            assertTrue(ready.await(10, TimeUnit.SECONDS), "workers not ready");
        } finally {
            gate.countDown();
        }
        var rows = new ArrayList<Response>();
        for (var future : futures) {
            var response = future.get(20, TimeUnit.SECONDS);
            rows.add(response);
            boolean denied = !response.ok() && rejection.test(response);
            if (round > 0) {
                samples.add(new Sample(name, round, size, response.status(), response.code(), denied,
                    !response.ok() && !denied, response.nanos() / 1000));
            }
        }
        String summary = name + " #" + round + ": " + rows.stream().map(Response::label).toList();
        assertTrue(rows.stream().allMatch(r -> r.ok() || rejection.test(r)), summary);
        assertEquals(successes, rows.stream().filter(Response::ok).count(), summary);
        return rows;
    }

    List<Response> replay(String name, int round, HttpRequest call, String idField) throws Exception {
        var results = race(name, round, Collections.nCopies(width, call), width, r -> false);
        String id = results.getFirst().data().path(idField).asText();
        assertFalse(id.isBlank(), name);
        for (var result : results) {
            assertEquals(id, result.data().path(idField).asText(), name);
        }
        return results;
    }

    private long percentile(long[] micros, double fraction) {
        return micros[(int)Math.ceil(fraction * micros.length) - 1];
    }

    void report(boolean verified, int rounds, long durationMillis) throws IOException {
        var report = new LinkedHashMap<String, Object>();
        report.put("verified", verified);
        report.put("endedAt", Instant.now().toString());
        report.put("measuredWallMillis", durationMillis);
        report.put("concurrency", width);
        report.put("rounds", rounds);
        report.put("java", Runtime.version().toString());
        report.put("os", System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        report.put("processors", Runtime.getRuntime().availableProcessors());
        report.put("maxHeapBytes", Runtime.getRuntime().maxMemory());
        Map<String, List<Sample>> groups = new LinkedHashMap<>();
        for (var s : samples) {
            groups.computeIfAbsent(s.scenario(), k -> new ArrayList<>()).add(s);
        }
        var summary = new ArrayList<Map<String, Object>>();
        groups.forEach((key, rows) -> {
            long[] times = rows.stream().mapToLong(Sample::micros).sorted().toArray();
            long conflicts = rows.stream().filter(Sample::expectedRejection).count();
            long errors = rows.stream().filter(Sample::failed).count();
            var row = Map.<String, Object>of("scenario", key, "concurrency", rows.getFirst().concurrency(), "requests",
                times.length, "expectedRejections", conflicts, "errors", errors, "p50Micros", percentile(times, .50),
                "p95Micros", percentile(times, .95), "errorPercent", 100.0 * errors / times.length);
            summary.add(row);
            System.out.println("LOAD " + row);
        });
        report.put("summary", summary);
        report.put("samples", samples);
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target", "load-report.json").toFile(), report);
    }

    @Override
    public void close() {
        pool.shutdownNow();
        client.close();
    }
}
