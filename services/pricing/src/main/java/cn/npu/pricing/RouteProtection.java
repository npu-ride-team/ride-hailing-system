package cn.npu.pricing;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class RouteProtection {
    final Gate estimates;
    final Gate measurements;

    RouteProtection(@Value("${d.route.estimate-concurrency}") int estimateConcurrency,
                    @Value("${d.route.measurement-concurrency}") int measurementConcurrency,
                    @Value("${d.route.window-size}") int window,
                    @Value("${d.route.failure-percent}") float failurePercent,
                    @Value("${d.route.open-seconds}") int openSeconds) {
        var config = breakerConfig(window, failurePercent, Duration.ofSeconds(openSeconds), Clock.systemUTC());
        estimates = new Gate("routeEstimate", estimateConcurrency, config);
        measurements = new Gate("tripMeasurement", measurementConcurrency, config);
    }

    static CircuitBreakerConfig breakerConfig(int window, float failurePercent, Duration openTime, Clock clock) {
        return CircuitBreakerConfig.custom()
                .slidingWindowSize(window)
                .minimumNumberOfCalls(window)
                .failureRateThreshold(failurePercent)
                .waitDurationInOpenState(openTime)
                .permittedNumberOfCallsInHalfOpenState(1)
                .clock(clock)
                .ignoreException(error -> error instanceof PricingError e && e.status < 500)
                .build();
    }

    record Snapshot(String state, int availablePermits, long dependencyFailures,
                    long capacityRejections, long openRejections) {}

    Map<String, Snapshot> metrics() {
        return Map.of("estimates", estimates.snapshot(), "measurements", measurements.snapshot());
    }

    static final class Gate {
        private final CircuitBreaker breaker;
        private final Bulkhead bulkhead;
        private final LongAdder dependencyFailures = new LongAdder();
        private final LongAdder capacityRejections = new LongAdder();
        private final LongAdder openRejections = new LongAdder();

        Gate(String name, int concurrency, CircuitBreakerConfig config) {
            breaker = CircuitBreaker.of(name, config);
            breaker.getEventPublisher().onError(event -> dependencyFailures.increment());
            bulkhead = Bulkhead.of(name, BulkheadConfig.custom()
                    .maxConcurrentCalls(concurrency).maxWaitDuration(Duration.ZERO).build());
        }

        <T> T call(Supplier<T> fetch) {
            try {
                // A caller rejected at local admission never reaches the upstream failure window.
                return bulkhead.executeSupplier(() -> breaker.executeSupplier(fetch));
            } catch (BulkheadFullException full) {
                capacityRejections.increment();
                throw new PricingError(503, "行程数据请求过多，请稍后重试");
            } catch (CallNotPermittedException open) {
                openRejections.increment();
                throw new PricingError(503, "行程数据服务暂时不可用，请稍后重试");
            }
        }

        Snapshot snapshot() {
            return new Snapshot(breaker.getState().name(), bulkhead.getMetrics().getAvailableConcurrentCalls(),
                    dependencyFailures.sum(), capacityRejections.sum(), openRejections.sum());
        }
    }
}
