package cn.npu.pricing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class PricingApplication {
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--import-legacy".equals(args[0])) {
            LegacyFareImport.run();
            return;
        }
        SpringApplication.run(PricingApplication.class, args);
    }
}
