package cn.npu.payment;

import java.util.Map;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="funds.channel-poll",havingValue="true")
class ChannelFollowup {
    private static final Logger log=LoggerFactory.getLogger(ChannelFollowup.class);
    private final Store store;
    private final Peers peers;
    private final Funds funds;
    private String paymentCursor="",refundCursor="";

    ChannelFollowup(Store store,Peers peers,Funds funds){this.store=store; this.peers=peers; this.funds=funds;}

    @Scheduled(fixedDelayString="${funds.poll-delay-ms:10000}",initialDelayString="${funds.poll-delay-ms:10000}")
    void poll(){
        paymentCursor=check("payments","UNKNOWN",paymentCursor);
        refundCursor=check("refunds","PROCESSING",refundCursor);
    }
    private String check(String kind,String pending,String cursor){
        // Scan bounded batches without starving later requests behind a permanently unknown result.
        var rows=store.all("SELECT id FROM "+kind+" WHERE status=? AND id>? ORDER BY id LIMIT 20",pending,cursor);
        for(Map<String,Object> row:rows){
            String id=(String)row.get("id");
            cursor=id;
            try{
                String status=peers.channelStatus(kind,id);
                if(!"SUCCESS".equals(status) && !"FAILED".equals(status)) continue;
                if("payments".equals(kind)) funds.resolvePayment(id,status.equals("SUCCESS"));
                else funds.resolveRefund(id,status.equals("SUCCESS"));
            }catch(RuntimeException problem){
                log.warn("channel_followup_pending kind={} reference={} error={}",kind,id,problem.getClass().getSimpleName());
            }
        }
        return rows.size()==20?cursor:"";
    }
}
