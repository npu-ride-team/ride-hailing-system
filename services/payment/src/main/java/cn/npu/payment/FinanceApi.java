package cn.npu.payment;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.payment.Store.number;
import static cn.npu.payment.Store.require;

@RestController
@RequestMapping("/api/finance")
class FinanceApi {
    private final Peers peers;
    private final Wallets wallets;
    private final Funds funds;
    private final Store store;
    private final Outbox outbox;
    private final RequestTrace trace;
    private final ReconcileJob reconciliation;

    FinanceApi(Peers peers, Wallets wallets, Funds funds, Store store, Outbox outbox, RequestTrace trace,
        ReconcileJob reconciliation) {
        this.peers = peers;
        this.wallets = wallets;
        this.funds = funds;
        this.store = store;
        this.outbox = outbox;
        this.trace = trace;
        this.reconciliation = reconciliation;
    }

    private Peers.Actor actor(String bearer, String role) {
        var actor = peers.identity(bearer);
        actor.require(role);
        return actor;
    }

    private Peers.Actor verify(String bearer, String role, String password) {
        var actor = actor(bearer, role);
        peers.reauth(bearer, password);
        return actor;
    }

    @GetMapping("/wallet")
    Object wallet(@RequestHeader("Authorization") String bearer) {
        return wallets.wallet(peers.identity(bearer).id());
    }

    @PutMapping("/preference")
    Object preference(@RequestHeader("Authorization") String bearer, @Valid @RequestBody Requests.Preference r) {
        return wallets.preference(actor(bearer, "PASSENGER").id(), r.channel());
    }

    @PutMapping("/account")
    Object account(@RequestHeader("Authorization") String bearer, @Valid @RequestBody Requests.Account r) {
        return wallets.account(verify(bearer, "DRIVER", r.password()).id(), r.accountLabel());
    }

    @GetMapping("/ledger")
    Object ledger(@RequestHeader("Authorization") String bearer) {
        return store.all(
            "SELECT delta_fen,kind,reference_id,created_at FROM entries WHERE owner_id=? ORDER BY id DESC LIMIT 100",
            peers.identity(bearer).id());
    }

    @GetMapping("/summary")
    Object summary(@RequestHeader("Authorization") String bearer, @RequestParam(required = false) String date) {
        var owner = actor(bearer, "DRIVER");
        return wallets.summary(owner.id(),
            date == null ? LocalDate.now(ZoneId.of("Asia/Shanghai")) : LocalDate.parse(date));
    }

    @PostMapping("/topups")
    Object topup(@RequestHeader("Authorization") String bearer, @Valid @RequestBody Requests.Topup r) {
        return wallets.topup(verify(bearer, "ADMIN", r.password()).id(), r);
    }

    @PostMapping("/orders/{order}/payments")
    Object pay(@PathVariable long order, @RequestHeader("Authorization") String bearer,
        @Valid @RequestBody Requests.Payment r) {
        var actor = actor(bearer, "PASSENGER");
        var previous = funds.replay(actor, order, r);
        if (previous != null) {
            return previous;
        }
        return funds.pay(actor, order, peers.order(order), peers.bill(order), r);
    }

    private void canRead(String bearer, long order) {
        var actor = peers.identity(bearer);
        if ("ADMIN".equals(actor.role())) {
            return;
        }
        var rows = store.all("SELECT passenger_id,driver_id FROM payments WHERE order_id=? LIMIT 1", order);
        long passenger, driver;
        if (rows.isEmpty()) {
            var remote = peers.order(order);
            passenger = remote.passengerId();
            driver = remote.driverId();
        } else {
            passenger = number(rows.get(0), "passengerId");
            driver = number(rows.get(0), "driverId");
        }
        require(actor.id() == passenger || actor.id() == driver, HttpStatus.FORBIDDEN, "无权读取他人资金记录");
    }

    @GetMapping("/orders/{order}/payments")
    Object payments(@PathVariable long order, @RequestHeader("Authorization") String bearer) {
        canRead(bearer, order);
        return store.all(
            "SELECT id,order_id,bill_id,amount_fen,channel,status,created_at FROM payments WHERE order_id=? ORDER BY created_at,id",
            order);
    }

    @PostMapping("/payments/{id}/resolve")
    Object resolvePayment(@PathVariable String id, @RequestHeader("Authorization") String bearer,
        @Valid @RequestBody Requests.Review r) {
        var admin = verify(bearer, "ADMIN", r.password());
        return funds.resolvePayment(id, r.approved(), "ADMIN", admin.id());
    }

    @PostMapping("/orders/{order}/refunds")
    Object refund(@PathVariable long order, @RequestHeader("Authorization") String bearer,
        @Valid @RequestBody Requests.Refund r) {
        return funds.refund(order, verify(bearer, "ADMIN", r.password()), r);
    }

    @GetMapping("/orders/{order}/refunds")
    Object refunds(@PathVariable long order, @RequestHeader("Authorization") String bearer) {
        canRead(bearer, order);
        return store.all(
            "SELECT id,order_id,payment_id,amount_fen,reason,status,created_at FROM refunds WHERE order_id=? ORDER BY created_at,id",
            order);
    }

    @PostMapping("/refunds/{id}/resolve")
    Object resolveRefund(@PathVariable String id, @RequestHeader("Authorization") String bearer,
        @Valid @RequestBody Requests.Review r) {
        var admin = verify(bearer, "ADMIN", r.password());
        return funds.resolveRefund(id, r.approved(), "ADMIN", admin.id());
    }

    @PostMapping("/withdrawals")
    Object withdraw(@RequestHeader("Authorization") String bearer, @Valid @RequestBody Requests.Withdrawal r) {
        return wallets.withdraw(verify(bearer, "DRIVER", r.password()).id(), r);
    }

    @GetMapping("/withdrawals")
    Object withdrawals(@RequestHeader("Authorization") String bearer) {
        var actor = peers.identity(bearer);
        if ("ADMIN".equals(actor.role())) {
            return store.all("SELECT * FROM withdrawals ORDER BY created_at DESC,id LIMIT 100");
        }
        actor.require("DRIVER");
        return store.all("SELECT * FROM withdrawals WHERE owner_id=? ORDER BY created_at DESC,id LIMIT 100",
            actor.id());
    }

    @PostMapping("/withdrawals/{id}/review")
    Object review(@PathVariable String id, @RequestHeader("Authorization") String bearer,
        @Valid @RequestBody Requests.Review r) {
        return wallets.review(id, r.approved(), verify(bearer, "ADMIN", r.password()).id());
    }

    @GetMapping("/reconciliation")
    Object differences(@RequestHeader("Authorization") String bearer) {
        actor(bearer, "ADMIN");
        return wallets.differences();
    }

    @GetMapping("/audit")
    Object audit(@RequestHeader("Authorization") String bearer, @RequestParam(required = false) String referenceId) {
        actor(bearer, "ADMIN");
        if (referenceId == null || referenceId.isBlank()) {
            return store.all("SELECT * FROM fund_audit ORDER BY id DESC LIMIT 100");
        }
        return store.all("SELECT * FROM fund_audit WHERE reference_id=? ORDER BY id DESC LIMIT 100", referenceId);
    }

    @GetMapping("/journal")
    Object journal(@RequestHeader("Authorization") String bearer, @RequestParam String referenceId) {
        actor(bearer, "ADMIN");
        return store.all("""
            SELECT owner_id,kind,reference_id,debit_account,credit_account,amount_fen,created_at
            FROM fund_journal WHERE reference_id=? ORDER BY created_at,kind
            """, referenceId);
    }

    @GetMapping("/operations")
    Object operations(@RequestHeader("Authorization") String bearer) {
        actor(bearer, "ADMIN");
        var metrics = new LinkedHashMap<>(outbox.operations());
        metrics.put("http", trace.metrics());
        metrics.put("reconciliation", reconciliation.report());
        return metrics;
    }

    @PostMapping("/outbox/{id}/replay")
    Object replay(@RequestHeader("Authorization") String bearer, @PathVariable String id,
        @Valid @RequestBody Requests.Password r) {
        var admin = verify(bearer, "ADMIN", r.password());
        outbox.replay(id, admin.id());
        return Map.of("state", "READY");
    }
}
