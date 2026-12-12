package cn.npu.payment;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.npu.payment.Store.*;

@Component
class Outbox {
    private static final Logger log=LoggerFactory.getLogger(Outbox.class);
    private final Store store;
    private final Peers peers;
    private final TransactionTemplate tx;
    Outbox(Store store,Peers peers,TransactionTemplate tx,Migrations migrations){this.store=store;this.peers=peers;this.tx=tx;}

    @Scheduled(fixedDelayString="${outbox.delay}",initialDelayString="${outbox.delay}")
    void deliver(){
        var batch=store.all("SELECT event_id FROM fund_events WHERE state='READY' AND next_attempt<=? ORDER BY next_attempt,event_id LIMIT 20",now());
        for(var event:batch) {
            String id=(String)event.get("eventId");
            tx.executeWithoutResult(unused->deliverOne(id));
        }
    }
    private void deliverOne(String id){
        var row=store.one("SELECT * FROM fund_events WHERE event_id=? FOR UPDATE",id);
        if(!"READY".equals(row.get("state"))) return;
        // The lock is scoped to this event. A crash after receiver acknowledgement may redeliver the same ID.
        var payload=new LinkedHashMap<String,Object>();
        for(String field:List.of("eventId","eventType","orderId","paymentId","refundId","amountFen"))
            if(row.get(field)!=null) payload.put(field,row.get(field));
        var created=store.db.queryForObject("SELECT created_at FROM fund_events WHERE event_id=?",Timestamp.class,id);
        payload.put("occurredAt",created.toInstant().toString());
        try {peers.publish(payload);}
        catch(RuntimeException ex){
            int attempts=((Number)row.get("attempts")).intValue()+1;
            String state=attempts>=8?"DEAD":"READY";
            var retry=Timestamp.from(Instant.now().plusSeconds(1L<<Math.min(attempts,6)));
            store.db.update("UPDATE fund_events SET attempts=?,state=?,next_attempt=?,last_error=? WHERE event_id=?",attempts,state,retry,"RECEIVER_UNAVAILABLE",id);
            log.warn("fund_event_delivery event={} order={} attempt={} state={}",id,row.get("orderId"),attempts,state);
            return;
        }
        store.db.update("UPDATE fund_events SET state='SENT',attempts=attempts+1,last_error=NULL WHERE event_id=?",id);
        log.info("fund_event_sent event={} order={} payment={}",id,row.get("orderId"),row.get("paymentId"));
    }
    void replay(String id){
        conflict(store.db.update("UPDATE fund_events SET state='READY',attempts=0,next_attempt=?,last_error=NULL WHERE event_id=? AND state IN ('READY','DEAD')",now(),id)==1,"仅可重放待发或投递失败事件");
    }
    Map<String,Object> operations(){
        return Map.of("pending",store.count("SELECT COUNT(*) FROM fund_events WHERE state='READY'"),
            "dead",store.count("SELECT COUNT(*) FROM fund_events WHERE state='DEAD'"),
            "sent",store.count("SELECT COUNT(*) FROM fund_events WHERE state='SENT'"),
            "unknown",store.count("SELECT COUNT(*) FROM payments WHERE status='UNKNOWN'"),
            "processingRefunds",store.count("SELECT COUNT(*) FROM refunds WHERE status='PROCESSING'"),
            "events",store.all("SELECT event_id,event_type,order_id,state,attempts,next_attempt,last_error FROM fund_events WHERE state<>'SENT' ORDER BY next_attempt LIMIT 100"));
    }
}
