package com.rh.notify.domain.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.notify.config.NotifyProperties;
import com.rh.notify.domain.model.PushCommand;
import com.rh.notify.infra.persistence.NotifyDeliveryRepository;
import com.rh.notify.infra.persistence.NotifyEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * 推送投递。
 *
 * <p>语义边界（service-catalog §8.2、IF-18）：</p>
 * <ul>
 *   <li>按 {@code eventId} 去重，重复投递返回 {@code replayed=true}；</li>
 *   <li>终端离线<b>不算失败</b>：记为 {@code OFFLINE}，由客户端重连后补查，服务端不补发历史事件；</li>
 *   <li>推送失败绝不阻塞主流程（调用方是 outbox，失败会重试）。</li>
 * </ul>
 */
@Service
public class DeliveryService {

    private static final Logger log = LoggerFactory.getLogger(DeliveryService.class);

    private final NotifyEventRepository eventRepository;
    private final NotifyDeliveryRepository deliveryRepository;
    private final ConnectionRegistry registry;
    private final ObjectMapper objectMapper;
    private final NotifyProperties properties;

    public DeliveryService(NotifyEventRepository eventRepository, NotifyDeliveryRepository deliveryRepository,
                           ConnectionRegistry registry, ObjectMapper objectMapper, NotifyProperties properties) {
        this.eventRepository = eventRepository;
        this.deliveryRepository = deliveryRepository;
        this.registry = registry;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public PushCommand.Receipt push(PushCommand command) {
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(command.payload());
        } catch (Exception ex) {
            payloadJson = "{}";
        }

        Instant now = Instant.now();
        Instant expiresAt = now.plus(properties.getEventRetentionDays(), ChronoUnit.DAYS);
        boolean first = eventRepository.insert(command.eventId(), command.eventType(), command.orderId(),
                command.bizVersion(), command.producer() == null ? "unknown" : command.producer(),
                payloadJson, now, expiresAt);

        if (!first) {
            log.info("重复事件，直接返回 eventId={} type={}", command.eventId(), command.eventType());
            return new PushCommand.Receipt(0, 0, 0, true);
        }

        int delivered = 0;
        int offline = 0;
        for (PushCommand.Target target : command.targets()) {
            deliveryRepository.upsertPending(command.eventId(), target.userId(), target.role());
            int connections = registry.sendToUser(target.userId(), target.role(),
                    command.eventId(), command.eventType(), command.payload());
            if (connections > 0) {
                deliveryRepository.mark(command.eventId(), target.userId(), target.role(), "SENT", null);
                delivered++;
            } else {
                deliveryRepository.mark(command.eventId(), target.userId(), target.role(), "OFFLINE", "no active connection");
                offline++;
            }
        }

        log.info("推送完成 eventId={} type={} targets={} delivered={} offline={}",
                command.eventId(), command.eventType(), command.targets().size(), delivered, offline);
        return new PushCommand.Receipt(command.targets().size(), delivered, offline, false);
    }
}
