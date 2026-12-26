package cn.npu.pricing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.pricing.Fares.City;
import static cn.npu.pricing.Fares.CityInfo;
import static cn.npu.pricing.Fares.Document;
import static cn.npu.pricing.Fares.QuoteInput;
import static cn.npu.pricing.Fares.RateInput;
import static cn.npu.pricing.Fares.Rule;

@RestController
class PricingApi {
    private final Pricing pricing;
    private final Peers peers;
    private final JdbcTemplate db;
    private final PricingAccessLog access;
    private final RouteProtection routes;

    PricingApi(Pricing pricing, Peers peers, JdbcTemplate db, PricingAccessLog access, RouteProtection routes) {
        this.pricing = pricing;
        this.peers = peers;
        this.db = db;
        this.access = access;
        this.routes = routes;
    }

    @GetMapping("/health")
    Map<String, String> health() {
        db.queryForObject("SELECT version_no FROM pricing_schema_version WHERE version_no=1", Integer.class);
        return Map.of("service", "pricing-service", "status", "UP");
    }

    @GetMapping("/internal/metrics")
    Map<String, Object> metrics(@RequestHeader(name = "X-Internal-Token", required = false) String token) {
        peers.authorizeInternal(token);
        Map<String, Object> result = new LinkedHashMap<>(access.counters());
        result.put("routeProtection", routes.metrics());
        return result;
    }

    @GetMapping("/api/pricing/cities")
    List<CityInfo> cities(@RequestHeader(name = "Authorization", required = false) String auth,
        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
        @RequestParam(defaultValue = "code") String sort, @RequestParam(defaultValue = "") String q) {
        return pricing.cities(peers.identity(auth).role().equals("ADMIN"), page, size, sort, q);
    }

    @PostMapping("/api/pricing/cities")
    City update(@RequestHeader(name = "Authorization", required = false) String auth, @Valid @RequestBody City body) {
        peers.identity(auth).requireRole("ADMIN");
        return pricing.updateCity(body);
    }

    @PostMapping("/api/pricing/rules")
    Rule publish(@RequestHeader(name = "Authorization", required = false) String auth,
        @Valid @RequestBody RateInput body) {
        peers.identity(auth).requireRole("ADMIN");
        return pricing.publish(body);
    }

    @GetMapping("/api/pricing/rules")
    List<Rule> rules(@RequestHeader(name = "Authorization", required = false) String auth,
        @RequestParam String cityCode, @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size) {
        peers.identity(auth);
        return pricing.rules(cityCode, page, size);
    }

    @PostMapping("/api/pricing/quotes")
    Document quote(@RequestHeader(name = "Authorization", required = false) String auth,
        @Valid @RequestBody QuoteInput body) {
        var user = peers.identity(auth);
        user.requireRole("PASSENGER");
        return pricing.quote(user.id(), body);
    }

    @GetMapping("/api/pricing/orders/{id}/bill")
    Document bill(@RequestHeader(name = "Authorization", required = false) String auth, @PathVariable long id) {
        return pricing.visibleBill(id, peers.identity(auth));
    }

    @PostMapping("/api/pricing/orders/{id}/bill")
    Document settle(@RequestHeader(name = "Authorization", required = false) String auth, @PathVariable long id) {
        return pricing.settle(id, peers.identity(auth));
    }

    @GetMapping("/internal/quotes/{id}")
    Document validate(@RequestHeader(name = "X-Internal-Token", required = false) String token,
        @PathVariable String id) {
        peers.authorizeInternal(token);
        return pricing.usableQuote(id);
    }

    @PutMapping("/internal/quotes/{id}/bindings/{orderId}")
    Document claim(@RequestHeader(name = "X-Internal-Token", required = false) String token, @PathVariable String id,
        @PathVariable long orderId) {
        peers.authorizeInternal(token);
        return pricing.claim(id, orderId);
    }

    @DeleteMapping("/internal/quotes/{id}/bindings/{orderId}")
    void release(@RequestHeader(name = "X-Internal-Token", required = false) String token, @PathVariable String id,
        @PathVariable long orderId, @RequestParam(defaultValue = "false") boolean aborted) {
        peers.authorizeInternal(token);
        pricing.release(id, orderId, aborted);
    }

    @GetMapping("/internal/bills/{id}")
    Document internalBill(@RequestHeader(name = "X-Internal-Token", required = false) String token,
        @PathVariable long id) {
        peers.authorizeInternal(token);
        return pricing.bill(id);
    }

    @PostMapping("/internal/bills/{id}")
    Document internalSettle(@RequestHeader(name = "X-Internal-Token", required = false) String token,
        @PathVariable long id) {
        peers.authorizeInternal(token);
        return pricing.settle(id, null);
    }
}
