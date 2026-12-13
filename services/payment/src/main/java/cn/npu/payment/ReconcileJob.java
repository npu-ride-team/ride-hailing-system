package cn.npu.payment;

import java.time.Instant;
import java.util.Map;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ReconcileJob {
    private static final Logger log=LoggerFactory.getLogger(ReconcileJob.class);
    private final Wallets wallets;
    private final ItemReconciliation reconciliation;
    private volatile Map<String,Object> lastRun=Map.of("state","WAITING");

    ReconcileJob(Wallets wallets, ItemReconciliation reconciliation, Migrations migrations) {
        this.wallets = wallets;
        this.reconciliation = reconciliation;
    }

    @Scheduled(fixedDelayString="${funds.reconcile-delay-ms:60000}",initialDelayString="${funds.reconcile-delay-ms:60000}")
    void inspect(){
        int accounts = wallets.differences().size();
        long items = reconciliation.inspect().count();
        String state = accounts == 0 && items == 0 ? "OK" : "MISMATCH";
        lastRun = Map.of("state", state, "accounts", accounts, "items", items, "checkedAt", Instant.now().toString());
        if (accounts > 0 || items > 0)
            log.warn("wallet_reconciliation state={} accounts={} items={}", state, accounts, items);
    }
    Map<String,Object> report(){return lastRun;}
}
