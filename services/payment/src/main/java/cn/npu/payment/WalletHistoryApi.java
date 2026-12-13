package cn.npu.payment;

import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/finance")
class WalletHistoryApi {
    private final Peers peers;
    private final WalletHistory history;

    WalletHistoryApi(Peers peers, WalletHistory history) {
        this.peers = peers;
        this.history = history;
    }

    @GetMapping("/ledger/page")
    WalletHistory.LedgerPage ledger(@RequestHeader("Authorization") String bearer,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue="") String kind, @RequestParam(defaultValue="") String cursor,
            @RequestParam(defaultValue="20") int size) {
        var driver = peers.identity(bearer);
        driver.require("DRIVER");
        return history.ledger(driver.id(), date == null ? LocalDate.now(WalletHistory.ZONE) : date, kind, cursor, size);
    }

    @GetMapping("/withdrawals/page")
    WalletHistory.WithdrawalPage withdrawals(@RequestHeader("Authorization") String bearer,
            @RequestParam(defaultValue="") String status, @RequestParam(defaultValue="") String id,
            @RequestParam(defaultValue="false") boolean overdue, @RequestParam(defaultValue="") String cursor,
            @RequestParam(defaultValue="20") int size) {
        var actor = peers.identity(bearer);
        if (!"ADMIN".equals(actor.role())) actor.require("DRIVER");
        if (overdue) actor.require("ADMIN");
        return history.withdrawals(actor, status, id, overdue, cursor, size);
    }
}
