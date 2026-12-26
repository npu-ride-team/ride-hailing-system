package cn.npu.ride;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 网约车系统唯一后端入口。
 *
 * <p>
 * A/B/D 的订单、计价与资金能力（{@code cn.npu.ride}）和 C 的地图、派单、推送模块 （{@code com.rh}）在同一个 Spring Boot 进程、同一个数据库、同一套端口上运行。
 * </p>
 */
@EnableScheduling
@SpringBootApplication(scanBasePackages = {"cn.npu.ride", "com.rh"})
public class RideApplication {
    public static void main(String[] args) {
        SpringApplication.run(RideApplication.class, args);
    }
}
