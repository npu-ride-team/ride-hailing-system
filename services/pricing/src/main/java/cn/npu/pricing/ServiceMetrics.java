package cn.npu.pricing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ServiceMetrics {
    private final String token;
    private final PricingAccessLog trace;

    ServiceMetrics(@Value("${D_MONITOR_TOKEN:}") String token, PricingAccessLog trace) {
        this.token = token;
        this.trace = trace;
    }

    @GetMapping(value = "/internal/prometheus", produces = "text/plain;version=0.0.4;charset=utf-8")
    ResponseEntity<String> scrape(@RequestHeader(value = "Authorization", defaultValue = "") String auth) {
        if (token.isBlank() || token.length() < 32) {
            return ResponseEntity.notFound().build();
        }
        if (!MessageDigest.isEqual(("Bearer " + token).getBytes(StandardCharsets.UTF_8),
            auth.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(401).build();
        }
        var stats = trace.counters();
        return ResponseEntity.ok("d_http_server_errors_total " + stats.get("serverErrors") + "\n"
            + "d_quote_requests_total " + stats.get("quoteRequests") + "\n" + "d_quote_duration_seconds_total "
            + stats.get("quoteTotalMicros") / 1e6 + "\n");
    }
}
