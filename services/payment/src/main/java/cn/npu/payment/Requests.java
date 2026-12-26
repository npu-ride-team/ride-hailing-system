package cn.npu.payment;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

class Requests {
    record Payment(@NotBlank @Size(max = 80) String requestKey,
        @NotBlank @Pattern(regexp = "BALANCE|WECHAT|ALIPAY") String channel,
        @NotBlank @Pattern(regexp = "SUCCESS|FAILURE|UNKNOWN") String outcome) {
    }

    record Refund(@NotBlank @Size(max = 80) String requestKey, @Min(1) @Max(999999999) long amountFen,
        @NotBlank @Size(max = 200) String reason, @NotBlank String password) {
    }

    record Withdrawal(@NotBlank @Size(max = 80) String requestKey, @Min(1) @Max(999999999) long amountFen,
        @NotBlank @Size(max = 80) String accountLabel, @NotBlank String password) {
    }

    record Topup(@NotBlank @Size(max = 80) String requestKey, @Min(1) long ownerId,
        @Min(1) @Max(999999999) long amountFen, @NotBlank String password) {
    }

    record Review(@NotNull Boolean approved, @NotBlank String password) {
    }

    record Account(@NotBlank @Size(max = 80) String accountLabel, @NotBlank String password) {
    }

    record Preference(@NotBlank @Pattern(regexp = "BALANCE|WECHAT|ALIPAY") String channel) {
    }

    record Password(@NotBlank String password) {
    }
}
