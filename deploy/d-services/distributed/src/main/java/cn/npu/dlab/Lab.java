package cn.npu.dlab;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;

@SpringBootApplication
@EnableScheduling
public class Lab {
    public static void main(String[] args) {
        SpringApplication.run(Lab.class, args);
    }

    @Bean
    HttpClient http() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    @Bean
    XxlJobSpringExecutor executor(@Value("${D_XXL_TOKEN}") String token, @Value("${D_XXL_ADMIN:}") String admin) {
        if (token.length() < 32) {
            throw new IllegalArgumentException("D_XXL_TOKEN must have at least 32 characters");
        }
        var executor = new XxlJobSpringExecutor();
        executor.setAppname("d-jobs");
        executor.setAdminAddresses(admin);
        executor.setAccessToken(token);
        executor.setPort(9999);
        executor.setLogPath("/tmp/d-job-logs");
        executor.setLogRetentionDays(7);
        return executor;
    }
}
