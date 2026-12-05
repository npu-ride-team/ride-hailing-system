package cn.npu.ride.integration;

import com.rh.dispatch.domain.port.NotifyPort;
import com.rh.notify.domain.model.PushCommand;
import com.rh.notify.domain.service.DeliveryService;
import org.springframework.stereotype.Component;

import java.util.List;

/** 推送 Port 的单体实现：不再走 HTTP，直接调用同进程的投递服务。 */
@Component
public class LocalNotifyPort implements NotifyPort {

    private final DeliveryService deliveryService;

    public LocalNotifyPort(DeliveryService deliveryService) {
        this.deliveryService = deliveryService;
    }

    @Override
    public Receipt push(Command command) {
        List<PushCommand.Target> targets = command.targets().stream()
                .map(target -> new PushCommand.Target(target.userId(), target.role()))
                .toList();
        PushCommand.Receipt receipt = deliveryService.push(new PushCommand(
                command.eventId(),
                command.eventType(),
                command.orderId(),
                command.bizVersion(),
                "ride-backend",
                targets,
                command.payload()));
        return new Receipt(receipt.accepted(), receipt.delivered(), receipt.offline(), receipt.replayed());
    }
}
