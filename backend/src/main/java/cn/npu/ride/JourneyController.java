package cn.npu.ride;

import java.math.BigDecimal;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/journeys/{id}")
public class JourneyController {
    private final AuthService auth;
    private final JourneyService service;
    private final OrderService orders;

    public JourneyController(AuthService auth, JourneyService service, OrderService orders) {
        this.auth = auth;
        this.service = service;
        this.orders = orders;
    }

    public record Message(@NotBlank @Size(max = 300) String content) {
    }

    public record Review(@Min(1) @Max(5) int rating, @NotNull @Size(max = 400) String comment) {
    }

    public record Issue(@NotNull @Pattern(regexp = "BILL|INCIDENT|COMPLAINT|APPEAL") String category,
        @NotBlank @Size(max = 600) String note) {
    }

    public record Resolution(@NotNull @Pattern(regexp = "CLOSED|REJECTED|CORRECTED") String result,
        @NotBlank @Size(max = 600) String note,
        @DecimalMax("999999.99") @Digits(integer = 6, fraction = 2) BigDecimal amount,
        @Pattern(regexp = "[0-9]{1,6}(?:\\.[0-9]{1,2})?", message = "原金额应为非负金额，最多两位小数") String expectedAmount,
        @Size(max = 72) String password) {
    }

    public record Stop(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max = 200) String reason) {
    }

    @GetMapping
    public Object view(@RequestHeader("Authorization") String a, @PathVariable long id) {
        return service.view(auth.user(a), id);
    }

    @GetMapping("/chat")
    public Object messages(@RequestHeader("Authorization") String a, @PathVariable long id,
        @RequestParam(defaultValue = "0") long after) {
        return service.chat(auth.user(a), id, after);
    }

    @PostMapping("/chat")
    public Object send(@RequestHeader("Authorization") String a, @PathVariable long id, @Valid @RequestBody Message m) {
        service.send(auth.user(a), id, m.content());
        return Map.of("sent", true);
    }

    @PostMapping("/review")
    public Object review(@RequestHeader("Authorization") String a, @PathVariable long id,
        @Valid @RequestBody Review r) {
        service.review(auth.user(a), id, r.rating(), r.comment());
        return Map.of("reviewed", true);
    }

    @PostMapping("/cases")
    public Object open(@RequestHeader("Authorization") String a, @PathVariable long id,
        @Valid @RequestBody Issue issue) {
        service.submit(auth.user(a), id, issue.category(), issue.note());
        return Map.of("submitted", true);
    }

    @PostMapping("/cases/{caseId}")
    public Object resolve(@RequestHeader("Authorization") String a, @PathVariable long id, @PathVariable long caseId,
        @Valid @RequestBody Resolution r) {
        var admin = auth.user(a);
        AuthService.role(admin, "ADMIN");
        if ("CORRECTED".equals(r.result())) {
            auth.verifyPassword(admin.id(), r.password());
        }
        BigDecimal expected = r.expectedAmount() == null ? null : new BigDecimal(r.expectedAmount());
        service.resolve(admin, id, caseId, r.result(), r.note(), r.amount(), expected);
        return Map.of("resolved", true);
    }

    @PostMapping("/interrupt")
    public Object stop(@RequestHeader("Authorization") String a, @PathVariable long id, @Valid @RequestBody Stop r) {
        orders.interrupt(auth.user(a), id, r.version(), r.reason());
        return Map.of("finished", true);
    }
}
