package cn.npu.ride;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:statement;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1", "ride.finance.recovery-ms=3600000"})
@AutoConfigureMockMvc
@Transactional
class PassengerStatementTest {
    static final String PATH = "/api/finance/passenger-statement";
    static final String PASSWORD = "test-password-123";
    @Autowired
    AuthService auth;
    @Autowired
    JdbcTemplate db;
    @Autowired
    MockMvc http;
    long rider, driver;
    String bearer;

    @BeforeEach
    void setup() {
        rider = auth.register("statement_rider", PASSWORD, "PASSENGER").id();
        driver = auth.register("statement_driver", PASSWORD, "DRIVER").id();
        bearer = "Bearer " + auth.login("statement_rider", PASSWORD).get("token");
        db.update("INSERT INTO fare_cities(code,name,enabled) VALUES ('STMT','测试城市',true)");
        db.update("""
            INSERT INTO fare_rules(id,city_code,vehicle_type,version,base_amount,included_km,per_km,per_minute)
            VALUES (901,'STMT','STANDARD',1,10,3,2,0)
            """);
    }

    void bill(long id, long owner, String status) {
        db.update(
            """
                INSERT INTO ride_orders(id,passenger_id,driver_id,city,origin_name,destination_name,distance_km,amount,status)
                VALUES (?,?,?,'STMT','学校','车站',4,12,?)
                """,
            id, owner, driver, status);
        db.update("""
            INSERT INTO fare_quotes(id,owner_id,rule_id,route_id,distance_km,duration_minutes,amount,expires_at)
            VALUES (?,?,901,'route',4,10,12,CURRENT_TIMESTAMP)
            """, "q" + id, owner);
        db.update("""
            INSERT INTO fare_bills(id,order_id,quote_id,rule_id,distance_km,duration_minutes,amount)
            VALUES (?,?,?,901,4,10,12)
            """, "b" + id, id, "q" + id);
    }

    void payment(long id, String key, String status) {
        db.update("""
            INSERT INTO money_payments(id,order_id,bill_id,passenger_id,driver_id,amount,channel,status,request_key)
            VALUES (?,?,?,?,?,12,'WECHAT',?,?)
            """, key, id, "b" + id, rider, driver, status, key);
    }

    @Test
    void groupedRetriesRefundsAndGlobalTotals() throws Exception {
        bill(1, rider, "PAYMENT_REQUESTED");
        bill(2, rider, "PAID");
        payment(2, "fail", "FAILED");
        payment(2, "ok", "SUCCESS");
        db.update("""
            INSERT INTO money_refunds(id,order_id,payment_id,amount,status,request_key,reason,actor_id)
            VALUES ('r1',2,'ok',3.20,'SUCCESS','key1','退回',?),('r2',2,'ok',1,'PENDING','key2','待处理',?)
            """, driver, driver);
        http.perform(get(PATH + "?size=1").header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items[0].orderId").value(1))
            .andExpect(jsonPath("$.items[0].canPay").value(true));
        http.perform(get(PATH + "?status=REFUND&orderId=2").header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.paid").value(12.0))
            .andExpect(jsonPath("$.refunded").value(3.2)).andExpect(jsonPath("$.net").value(8.8))
            .andExpect(jsonPath("$.openCount").value(1)).andExpect(jsonPath("$.items[0].channel").value("WECHAT"))
            .andExpect(jsonPath("$.items[0].refundStatus").value("PENDING"))
            .andExpect(jsonPath("$.items[0].pendingRefund").value(1.0))
            .andExpect(jsonPath("$.items[0].net").value(8.8));
        payment(1, "retry", "FAILED");
        payment(1, "unknown", "UNKNOWN");
        http.perform(get(PATH + "?status=OPEN").header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].status").value("UNKNOWN"))
            .andExpect(jsonPath("$.items[0].canPay").value(false)).andExpect(jsonPath("$.net").value(8.8));
    }

    @Test
    void emptyScopeOtherUsersAndInvalidFilters() throws Exception {
        bill(3, auth.register("other_rider", PASSWORD, "PASSENGER").id(), "PAYMENT_REQUESTED");
        http.perform(get(PATH + "?orderId=3").header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.openCount").value(0))
            .andExpect(jsonPath("$.net").value(0.0));
        String driverToken = "Bearer " + auth.login("statement_driver", PASSWORD).get("token");
        http.perform(get(PATH).header("Authorization", driverToken)).andExpect(status().isForbidden());
        for (String filter : new String[] {"page=0", "size=101", "orderId=-1", "status=INVALID"}) {
            http.perform(get(PATH + "?" + filter).header("Authorization", bearer)).andExpect(status().isBadRequest());
        }
    }
}
