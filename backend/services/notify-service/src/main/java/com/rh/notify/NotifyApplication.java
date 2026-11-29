package com.rh.notify;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 消息服务（SVC-09，端口 8095）。
 *
 * <p>SSE 连接管理、订阅鉴权（一次性 ticket）、推送投递与去重、重连补查。服务端不保证事件不丢，
 * 只保证"可补查"——客户端重连后必须调用业务查询接口恢复真实状态（service-catalog §8.2）。</p>
 */
@SpringBootApplication
@EnableScheduling
public class NotifyApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotifyApplication.class, args);
    }
}
