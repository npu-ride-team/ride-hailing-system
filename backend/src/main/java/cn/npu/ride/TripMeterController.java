package cn.npu.ride;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TripMeterController {
    private final OrderService orders;
    private final AuthService auth;
    private final TripMeter meter;

    public TripMeterController(OrderService orders, AuthService auth, TripMeter meter) {
        this.orders = orders;
        this.auth = auth;
        this.meter = meter;
    }

    @GetMapping("/api/orders/{id}/meter")
    public TripMeter.Reading read(@RequestHeader("Authorization") String token, @PathVariable long id) {
        orders.detail(auth.user(token), id);
        return meter.read(id);
    }

    @PostMapping("/api/orders/{id}/meter/recover")
    public TripMeter.Reading recover(@RequestHeader("Authorization") String token, @PathVariable long id) {
        return meter.recoverFinished(id, auth.user(token));
    }
}
