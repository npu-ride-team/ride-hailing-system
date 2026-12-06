package cn.npu.ride;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/** 启动时创建管理员，并为全新的本地库准备一个可直接演示的运营城市。 */
@Component
@Order(10)
public class AdminBootstrap implements ApplicationRunner {

    private final AuthService auth;
    private final JdbcTemplate db;

    public AdminBootstrap(AuthService auth, JdbcTemplate db) {
        this.auth = auth;
        this.db = db;
    }

    @Override
    public void run(ApplicationArguments args) {
        String password = System.getenv("RIDE_ADMIN_PASSWORD");
        if (password != null && !password.isBlank()) {
            auth.bootstrapAdmin(System.getenv().getOrDefault("RIDE_ADMIN_USERNAME", "admin"), password);
        }
        seedDemoCity();
    }

    /**
     * 仅在城市表为空时写入西安。已有配置绝不被覆盖；测试库每条用例会自行清理数据。
     */
    private void seedDemoCity() {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM fare_cities", Integer.class);
        if (count == null || count > 0) {
            return;
        }
        db.update("INSERT INTO fare_cities(code,name,enabled) VALUES ('XIAN','西安',TRUE)");
        db.update("""
                INSERT INTO fare_rules(city_code,vehicle_type,version,base_amount,included_km,per_km,per_minute)
                VALUES ('XIAN','ECONOMY',1,?,?,?,?)
                """, new BigDecimal("10.00"), new BigDecimal("3.00"),
                new BigDecimal("2.00"), new BigDecimal("0.00"));
    }
}
