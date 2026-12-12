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
    private volatile Map<String,Object> lastRun=Map.of("state","WAITING");

    ReconcileJob(Wallets wallets,Migrations migrations){this.wallets=wallets;}

    @Scheduled(fixedDelayString="${funds.reconcile-delay-ms:60000}",initialDelayString="${funds.reconcile-delay-ms:60000}")
    void inspect(){
        var rows=wallets.differences();
        String state=rows.isEmpty()?"OK":"MISMATCH";
        lastRun=Map.of("state",state,"accounts",rows.size(),"checkedAt",Instant.now().toString());
        if(!rows.isEmpty()) log.warn("wallet_reconciliation state={} accounts={}",state,rows.size());
    }
    Map<String,Object> report(){return lastRun;}
}
