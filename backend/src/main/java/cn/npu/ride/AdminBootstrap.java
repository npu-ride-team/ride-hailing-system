package cn.npu.ride;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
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
    @Transactional
    public void run(ApplicationArguments args) {
        String password = System.getenv("RIDE_ADMIN_PASSWORD");
        if (password != null && !password.isBlank()) {
            auth.bootstrapAdmin(System.getenv().getOrDefault("RIDE_ADMIN_USERNAME", "admin"), password);
        }
        seedDemoCity();
        seedGuides();
    }

    // 仅首次安装时填入基础说明。管理员下架、删光文章后重启也不恢复。
    private void seedGuides() {
        if (!db.queryForList("SELECT content_key FROM ride_initial_content WHERE content_key='guides-v1'").isEmpty()) return;
        db.update("INSERT INTO ride_initial_content(content_key) VALUES ('guides-v1')");
        if (db.queryForObject("SELECT COUNT(*) FROM ride_guides", Integer.class)>0) return;
        db.update("""
                INSERT INTO ride_guides(category,title,content,faq,published,editor) VALUES
                ('乘车','叫车后一直没有司机接单怎么办？',
                '确认上车点和车型，等待附近司机上线。等待超时后可重新匹配，也可在上车前免费取消。',TRUE,TRUE,0),
                ('司机','出车前需要完成哪些步骤？',
                '在个人中心提交证件。审核通过并绑定车辆后，选择车辆可运营的城市。在工作台允许定位，确认出车并保持页面连接。',TRUE,TRUE,0),
                ('支付','实际车费与预估不一致怎么办？',
                '预估采用规划路线，实际账单按上车后的有效轨迹和时长计算。打开订单的行程详情，核对计费明细并提交账单申诉。支付结果待核对时，请勿重复付款。',TRUE,TRUE,0)
                """);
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
