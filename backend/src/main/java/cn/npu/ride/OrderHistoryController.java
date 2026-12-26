package cn.npu.ride;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/order-history")
public class OrderHistoryController {
    private final AuthService auth;
    private final OrderHistoryService history;

    public OrderHistoryController(AuthService auth, OrderHistoryService history) {
        this.auth = auth;
        this.history = history;
    }

    @GetMapping
    public OrderHistoryService.Page list(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestParam(defaultValue = "ALL") String status,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        @RequestParam(required = false) String passenger, @RequestParam(required = false) Long participant,
        @RequestParam(required = false) String contact, @RequestParam(required = false) Long orderId,
        @RequestParam(required = false) Long beforeId, @RequestParam(defaultValue = "20") int limit) {
        return history.search(auth.user(bearer), status, from, to, passenger, orderId, beforeId, limit, participant,
            contact);
    }

    @GetMapping("/{id}")
    public OrderHistoryService.Detail detail(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id) {
        return history.detail(auth.user(bearer), id);
    }

    @GetMapping("/today")
    public OrderHistoryService.Today today(@RequestHeader(value = "Authorization", required = false) String bearer) {
        return history.today(auth.user(bearer));
    }
}
