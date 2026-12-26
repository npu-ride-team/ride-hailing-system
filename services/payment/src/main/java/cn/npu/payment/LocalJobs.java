package cn.npu.payment;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The regular D profile keeps its original timers. External scheduling is an explicit lab option. */
@Component
@ConditionalOnProperty(name = "funds.external-jobs", havingValue = "false", matchIfMissing = true)
class LocalJobs {
    private final Outbox outbox;
    private final ReconcileJob reconciliation;
    private final ObjectProvider<ChannelFollowup> channels;

    LocalJobs(Outbox outbox, ReconcileJob reconciliation, ObjectProvider<ChannelFollowup> channels) {
        this.outbox = outbox;
        this.reconciliation = reconciliation;
        this.channels = channels;
    }

    @Scheduled(fixedDelayString = "${outbox.delay}", initialDelayString = "${outbox.delay}")
    void deliver() {
        outbox.deliver();
    }

    @Scheduled(fixedDelayString = "${funds.reconcile-delay-ms:60000}",
        initialDelayString = "${funds.reconcile-delay-ms:60000}")
    void inspect() {
        reconciliation.inspect();
    }

    @Scheduled(fixedDelayString = "${funds.poll-delay-ms:10000}", initialDelayString = "${funds.poll-delay-ms:10000}")
    void poll() {
        channels.ifAvailable(ChannelFollowup::poll);
    }
}
