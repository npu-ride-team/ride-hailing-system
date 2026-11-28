package cn.npu.ride;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
@Component
public class AdminBootstrap implements ApplicationRunner {
    private final AuthService auth;
    public AdminBootstrap(AuthService auth) { this.auth = auth; }
    public void run(ApplicationArguments args) {
        String password = System.getenv("RIDE_ADMIN_PASSWORD");
        if (password != null && !password.isBlank()) auth.bootstrapAdmin(System.getenv().getOrDefault("RIDE_ADMIN_USERNAME", "admin"), password);
    }
}
