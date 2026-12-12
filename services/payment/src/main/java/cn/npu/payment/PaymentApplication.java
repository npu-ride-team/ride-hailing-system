package cn.npu.payment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class PaymentApplication {
    public static void main(String[] args) throws Exception {
        if (java.util.Arrays.asList(args).contains("--import-legacy")) {
            LegacyImport.run();
            return;
        }
        SpringApplication.run(PaymentApplication.class, args);
    }
}
