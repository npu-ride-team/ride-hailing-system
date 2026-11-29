package com.rh.dispatch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 调度服务（SVC-07，端口 8093）。
 *
 * <p>职责：司机工作状态与运营城市、位置上报与轨迹、候选筛选与派单任务、今日在线时长。
 * 派单引擎作为本服务内的 {@code DispatchEngine} 模块，不单独部署（service-catalog §1）。</p>
 */
@SpringBootApplication
@EnableScheduling
public class DispatchApplication {

    public static void main(String[] args) {
        SpringApplication.run(DispatchApplication.class, args);
    }
}
