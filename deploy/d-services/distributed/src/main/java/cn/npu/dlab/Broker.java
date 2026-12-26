package cn.npu.dlab;

import jakarta.annotation.PreDestroy;

import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

@Component
class Broker {
    static final String TOPIC = "RideDFunds";
    private final DefaultMQProducer producer = new DefaultMQProducer("RideDFundsOutbox");
    private final DefaultMQPushConsumer consumer = new DefaultMQPushConsumer("RideDFundsInbox");
    private final ObjectMapper mapper;

    Broker(@Value("${D_NAMESRV}") String nameserver, ObjectMapper mapper, Inbox inbox) throws Exception {
        this.mapper = mapper;
        producer.setNamesrvAddr(nameserver);
        producer.setRetryTimesWhenSendFailed(0); // the funding outbox owns publication retries
        producer.setSendMsgTimeout(1800);
        consumer.setNamesrvAddr(nameserver);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.subscribe(TOPIC, "*");
        consumer.registerMessageListener((MessageListenerConcurrently)(messages, context) -> {
            for (var message : messages) {
                try {
                    inbox.receive(message.getBody());
                } catch (Exception problem) {
                    LoggerFactory.getLogger(Broker.class).warn("Inbox rejected message={} type={}", message.getMsgId(),
                        problem.getClass().getSimpleName());
                    return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                }
            }
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        });
        producer.start();
        consumer.start();
    }

    void publish(Inbox.Fact fact) throws Exception {
        var message = new Message(TOPIC, fact.eventType(), fact.eventId(), mapper.writeValueAsBytes(fact));
        if (producer.send(message).getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("Unconfirmed broker write");
        }
    }

    @PreDestroy
    void close() {
        try {
            consumer.shutdown();
        } finally {
            producer.shutdown();
        }
    }
}
