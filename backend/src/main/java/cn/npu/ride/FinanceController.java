package cn.npu.ride;

import java.math.BigDecimal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/finance")
public class FinanceController {
    private final AuthService auth;
    private final FinanceService money;

    public FinanceController(AuthService auth, FinanceService money) {
        this.auth = auth;
        this.money = money;
    }

    public record Pay(@NotBlank @Size(max = 80) String requestKey, @NotBlank String channel, @NotBlank String outcome) {
    }

    public record Preference(@NotBlank String channel) {
    }

    public record PayoutAccount(@NotBlank @Size(max = 80) String accountLabel,
        @NotBlank @Size(max = 72) String password) {
    }

    public record Topup(@Positive long ownerId,
        @NotNull @DecimalMin("0.01") @DecimalMax("9999999.99") @Digits(integer = 7, fraction = 2) BigDecimal amount,
        @NotBlank @Size(max = 80) String requestKey, @NotBlank @Size(max = 72) String password) {
    }

    public record Withdrawal(
        @NotNull @DecimalMin("0.01") @DecimalMax("9999999.99") @Digits(integer = 7, fraction = 2) BigDecimal amount,
        @NotBlank @Size(max = 80) String accountLabel, @NotBlank @Size(max = 80) String requestKey,
        @NotBlank @Size(max = 72) String password) {
    }

    public record Decision(@NotNull Boolean approved, @NotBlank @Size(max = 72) String password) {
    }

    public record Review(@NotNull Boolean approved, @NotBlank @Size(max = 72) String password,
        @Size(max = 200) String reason) {
    }

    public record Refund(
        @NotNull @DecimalMin("0.01") @DecimalMax("9999999.99") @Digits(integer = 7, fraction = 2) BigDecimal amount,
        @NotBlank @Size(max = 80) String requestKey, @NotBlank @Size(max = 200) String reason,
        @NotBlank @Size(max = 72) String password, @Size(max = 16) String responsibility) {
    }

    @GetMapping("/wallet")
    public Object wallet(@RequestHeader(value = "Authorization", required = false) String a) {
        return money.wallet(auth.user(a));
    }

    @GetMapping("/orders/{id}/checkout")
    public FinanceService.Checkout checkout(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id) {
        return money.checkout(auth.user(bearer), id);
    }

    @GetMapping("/payout-account")
    public Object payoutAccount(@RequestHeader(value = "Authorization", required = false) String bearer) {
        return money.payoutAccount(auth.user(bearer));
    }

    @PutMapping("/payout-account")
    public Object bindPayoutAccount(@RequestHeader(value = "Authorization", required = false) String bearer,
        @Valid @RequestBody PayoutAccount account) {
        return money.bindPayoutAccount(auth.user(bearer), account.accountLabel(), account.password());
    }

    @GetMapping("/summary")
    public Object summary(@RequestHeader(value = "Authorization", required = false) String a) {
        return money.summary(auth.user(a));
    }

    @PutMapping("/preference")
    public Object preference(@RequestHeader(value = "Authorization", required = false) String a,
        @Valid @RequestBody Preference r) {
        return money.preference(auth.user(a), r.channel());
    }

    @PostMapping("/topups")
    public Object topup(@RequestHeader(value = "Authorization", required = false) String a,
        @Valid @RequestBody Topup r) {
        return money.topup(auth.user(a), r.ownerId(), r.amount(), r.requestKey(), r.password());
    }

    @PostMapping("/orders/{id}/payments")
    public Object pay(@RequestHeader(value = "Authorization", required = false) String a, @PathVariable long id,
        @Valid @RequestBody Pay r) {
        return money.pay(auth.user(a), id, r.requestKey(), r.channel(), r.outcome());
    }

    @GetMapping("/orders/{id}/payments")
    public Object payments(@RequestHeader(value = "Authorization", required = false) String a, @PathVariable long id) {
        return money.payments(auth.user(a), id);
    }

    @PostMapping("/payments/{id}/resolve")
    public Object resolve(@RequestHeader(value = "Authorization", required = false) String a, @PathVariable String id,
        @Valid @RequestBody Decision r) {
        return money.resolve(auth.user(a), id, r.approved(), r.password());
    }

    public record WithdrawalLookup(@NotBlank @Size(max = 80) String requestKey) {
    }

    // 仅查询，使用请求体以免请求键进入 URL 和访问日志。
    @PostMapping("/withdrawals/lookup")
    public Object lookup(@RequestHeader(value = "Authorization", required = false) String token,
        @Valid @RequestBody WithdrawalLookup request) {
        return money.lookupWithdrawal(auth.user(token), request.requestKey());
    }

    @PostMapping("/withdrawals")
    public Object withdraw(@RequestHeader(value = "Authorization", required = false) String a,
        @Valid @RequestBody Withdrawal r) {
        return money.withdraw(auth.user(a), r.amount(), r.accountLabel(), r.requestKey(), r.password());
    }

    @PostMapping("/withdrawals/{id}/review")
    public Object review(@RequestHeader(value = "Authorization", required = false) String token,
        @PathVariable String id, @Valid @RequestBody Review r) {
        return money.reviewWithdrawal(auth.user(token), id, r.approved(), r.password(), r.reason());
    }

    @PostMapping("/refunds/{id}/review")
    public Object reviewRefund(@RequestHeader(value = "Authorization", required = false) String token,
        @PathVariable String id, @Valid @RequestBody Review r) {
        return money.reviewRefund(auth.user(token), id, r.approved(), r.password(), r.reason());
    }

    @PostMapping("/orders/{id}/refunds")
    public Object refund(@RequestHeader(value = "Authorization", required = false) String a, @PathVariable long id,
        @Valid @RequestBody Refund r) {
        return money.refund(auth.user(a), id, r.amount(), r.requestKey(), r.reason(), r.password(), r.responsibility());
    }

    @GetMapping("/orders/{id}/refunds")
    public Object refunds(@RequestHeader(value = "Authorization", required = false) String a, @PathVariable long id) {
        return money.refunds(auth.user(a), id);
    }
}
