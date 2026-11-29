package com.rh.dispatch.domain.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.id.Ulid;
import com.rh.dispatch.infra.persistence.OutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发件箱写入。
 *
 * <p>必须在<b>业务事务内</b>调用：业务数据与待发事件一起提交，提交成功才可能发送；
 * 发送失败由 {@link OutboxRelay} 重试，不会出现"消息发了但数据没落库"或反之。</p>
 */
@Service
public class OutboxService {

    private static final Logger log = LoggerFactory.getLogger(OutboxService.class);

    public static final String DEST_NOTIFY = "NOTIFY";
    public static final String DEST_ORDER = "ORDER";

    private final OutboxRepository repository;
    private final ObjectMapper objectMapper;

    public OutboxService(OutboxRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public String record(String destination, String eventType, String aggregateId, Long aggregateVersion,
                         Object payload) {
        String eventId = Ulid.newId("evt");
        try {
            String json = objectMapper.writeValueAsString(payload);
            repository.insert(new OutboxEvent(0L, eventId, destination, eventType, aggregateId,
                    aggregateVersion, json, "NEW", 0, Instant.now()));
        } catch (Exception ex) {
            throw new IllegalStateException("写入发件箱失败: " + eventType, ex);
        }
        log.debug("outbox 记录 eventId={} type={} aggregate={}", eventId, eventType, aggregateId);
        return eventId;
    }

    /**
     * 推送类事件：把 targets 一并落库，relay 发送时直接用。
     *
     * <p>{@code eventId} 在写入时生成一次，重试复用同一个，notify-service 据此去重。</p>
     */
    public String recordPush(String eventType, String orderId, Long bizVersion,
                             List<Map<String, String>> targets, Map<String, Object> payload) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("orderId", orderId);
        envelope.put("bizVersion", bizVersion == null ? 0L : bizVersion);
        envelope.put("targets", targets);
        envelope.put("payload", payload);
        return record(DEST_NOTIFY, eventType, "order:" + orderId, bizVersion, envelope);
    }
}
