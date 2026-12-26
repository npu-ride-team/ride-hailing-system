package cn.npu.payment;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ReconciliationApi {
    private final Peers peers;
    private final ItemReconciliation reconciliation;

    ReconciliationApi(Peers peers, ItemReconciliation reconciliation) {
        this.peers = peers;
        this.reconciliation = reconciliation;
    }

    @GetMapping("/api/finance/reconciliation/items")
    List<ItemReconciliation.Difference> items(@RequestHeader("Authorization") String bearer) {
        peers.identity(bearer).require("ADMIN");
        return reconciliation.inspect().items();
    }
}
