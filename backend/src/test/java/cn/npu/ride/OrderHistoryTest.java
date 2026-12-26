package cn.npu.ride;

import com.rh.common.time.Times;
import com.rh.dispatch.infra.persistence.OnlineDurationRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:history_test;MODE=MySQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
class OrderHistoryTest {
    private static final String PASSWORD = "history-test-only";
    private static final String API = "/api/order-history";
    @Autowired MockMvc http;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate db;
    @Autowired OnlineDurationRepository durations;
    private long rider, other, driver;
    private String riderToken, adminToken, driverToken;

    @BeforeAll
    void users() {
        rider = auth.register("history_rider", PASSWORD, "PASSENGER").id();
        other = auth.register("history_other", PASSWORD, "PASSENGER").id();
        driver = auth.register("history_driver", PASSWORD, "DRIVER").id();
        auth.bootstrapAdmin("history_admin", PASSWORD);
        riderToken = token("history_rider");
        driverToken = token("history_driver");
        adminToken = token("history_admin");
    }

    private String token(String user) {
        return "Bearer " + auth.login(user, PASSWORD).get("token");
    }

    private void order(long id, long passenger, Long assigned, String state, Instant created) {
        db.update("""
                INSERT INTO ride_orders(id,passenger_id,driver_id,city,origin_name,destination_name,
                                        distance_km,amount,status,created_at)
                VALUES (?,?,?,'西安','学校','车站',5,15,?,?)
                """, id, passenger, assigned, state, Timestamp.from(created));
    }

    private ResultActions query(String bearer, String suffix) throws Exception {
        return http.perform(get(API + suffix).header("Authorization", bearer));
    }

    @Test
    void historyEnforcesOwnershipOnListAndDetails() throws Exception {
        Instant created = Instant.now().minusSeconds(1);
        order(1, rider, driver, "ARRIVED", created);
        order(2, other, null, "WAITING", created);
        http.perform(get(API)).andExpect(status().isUnauthorized());
        query(riderToken, "?status=ACTIVE").andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].driver").value("#" + driver));
        query(driverToken, "/1").andExpect(status().isOk())
                .andExpect(jsonPath("$.order.passenger").value("#" + rider));
        query(riderToken, "/2").andExpect(status().isNotFound());
        query(driverToken, "/2").andExpect(status().isNotFound());
        query(driverToken, "?passenger=history_rider").andExpect(status().isForbidden());
        query(adminToken, "?passenger=history_other").andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].passenger").value("history_other"));
        query(adminToken, "/1").andExpect(jsonPath("$.order.driver").value("history_driver"));
    }

    @Test
    void cutoffUsesShanghaiCalendarAcrossLeapDay() {
        assertEquals(Instant.parse("2023-02-28T15:30:00Z"),
                OrderHistoryService.cutoff(Instant.parse("2024-02-29T15:30:00Z")));
        assertEquals(Instant.parse("2023-02-28T16:30:00Z"),
                OrderHistoryService.cutoff(Instant.parse("2024-02-29T16:30:00Z")));
    }

    @Test
    void briefAndDriverWorkbenchApplyTheSameRetentionRuleAsHistory() throws Exception {
        Instant old = Times.startOfDay(Times.today().minusMonths(13));
        order(11, rider, driver, "PAID", old);
        order(12, rider, driver, "CANCELLED", old);
        order(13, rider, driver, "PAYMENT_REQUESTED", old);
        order(14, rider, driver, "PAID", Instant.now().minusSeconds(60));
        for (String token : new String[]{riderToken, driverToken}) {
            for (long id : new long[]{11, 12}) {
                http.perform(get("/api/order/" + id).header("Authorization", token))
                        .andExpect(status().isNotFound());
            }
            http.perform(get("/api/order/13").header("Authorization", token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value(7));
        }
        http.perform(get("/api/order/11").header("Authorization", adminToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value(8));
        http.perform(get("/api/order/background").header("Authorization", driverToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[*].orderId", org.hamcrest.Matchers.containsInAnyOrder("13", "14")))
                .andExpect(jsonPath("$.data[0].cityCode").value("XIAN"));
    }

    @Test
    void orderListRejectsInvalidFiltersAcrossEndpoints() throws Exception {
        for (String suffix : new String[]{"?orderNo=0", "?startDate=0999-12-31", "?endDate=9999-12-31"}) {
            http.perform(get("/api/order/get-all-orders" + suffix).header("Authorization", riderToken))
                    .andExpect(status().isBadRequest());
            http.perform(get("/dev-api/order/list" + suffix).header("Authorization", adminToken))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void shanghaiDatesAreInclusiveAndOldOrdersCannotBeReadById() throws Exception {
        LocalDate day = Times.today().minusDays(2);
        order(1, rider, null, "CANCELLED", Times.startOfDay(day));
        order(2, rider, null, "CANCELLED", Times.endOfDayExclusive(day));
        order(3, rider, null, "CANCELLED", Times.startOfDay(day.minusMonths(12)));
        query(riderToken, "?from=" + day + "&to=" + day).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].id").value("1"));
        query(adminToken, "?status=CANCELLED").andExpect(jsonPath("$.items", hasSize(3)));
        query(adminToken, "/3").andExpect(status().isOk());
        query(riderToken,"?participant="+driver).andExpect(status().isForbidden());
        query(riderToken, "/3").andExpect(status().isNotFound());
        query(adminToken, "?from=2025-01-01&to=2024-12-31").andExpect(status().isBadRequest());
        query(riderToken, "?status=INVALID").andExpect(status().isBadRequest());
    }

    @Test
    void scrollKeepsItsPlaceWhenNewOrdersArriveAndRejectsOversizePages() throws Exception {
        Instant created = Instant.now().minusSeconds(1);
        for (int id = 1; id <= 101; id++) order(id, rider, driver, "PAID", created);
        query(driverToken, "?limit=101").andExpect(status().isBadRequest());
        query(driverToken, "?limit=100&status=COMPLETED").andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(100)))
                .andExpect(jsonPath("$.nextBeforeId").value("2"));
        order(102, rider, driver, "PAID", created);
        query(driverToken, "?limit=100&beforeId=2&status=PAID")
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value("1"));
    }

    private void paidOrderWithTwoRefunds() {
        order(1, rider, driver, "PAID", Instant.now().minusSeconds(1));
        db.update("INSERT INTO ride_events(order_id,actor_id,action) VALUES(1,?,'accept')", driver);
        db.update("""
                INSERT INTO fare_quotes(id,owner_id,rule_id,route_id,distance_km,duration_minutes,amount,expires_at)
                SELECT 'q',?,id,'route',5,10,14,CURRENT_TIMESTAMP FROM fare_rules WHERE city_code='XIAN'
                  AND vehicle_type='ECONOMY' AND version=1
                """, rider);
        db.update("INSERT INTO fare_order_quotes(order_id,quote_id) VALUES (1,'q')");
        db.update("""
                INSERT INTO fare_bills(id,order_id,quote_id,rule_id,distance_km,duration_minutes,amount)
                SELECT 'bill',1,id,rule_id,5.5,12,15 FROM fare_quotes WHERE id='q'
                """);
        for (String state : new String[]{"FAILED", "SUCCESS"}) {
            db.update("""
                    INSERT INTO money_payments(id,order_id,bill_id,passenger_id,driver_id,amount,channel,status,request_key)
                    VALUES (?,1,'bill',?,?,15,'ALIPAY',?,?)
                    """, state, rider, driver, state, state);
        }
        for (String id : new String[]{"ref1", "ref2"}) {
            db.update("""
                    INSERT INTO money_refunds(id,order_id,payment_id,amount,status,request_key,reason,actor_id)
                    SELECT ?,1,'SUCCESS',2,'SUCCESS',?,'测试',id FROM ride_users WHERE username='history_admin'
                    """, id, id);
        }
    }

    @Test
    void traceIsAdminOnlyAndKeepsIndependentPaymentAndRefundRecords() throws Exception {
        paidOrderWithTwoRefunds();
        db.update("INSERT INTO money_payment_splits(payment_id,platform_rate,platform_amount,driver_amount) VALUES('SUCCESS',20,3,12)");
        db.update("INSERT INTO money_refund_splits(refund_id,platform_amount,driver_amount) VALUES('ref1',0.40,1.60)");
        String path = "/api/admin/orders/1/trace";
        http.perform(get(path)).andExpect(status().isUnauthorized());
        for (var token : new String[]{riderToken,driverToken}) {
            http.perform(get(path).header("Authorization",token)).andExpect(status().isForbidden());
        }
        http.perform(get(path).header("Authorization",adminToken)).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value("1"))
                .andExpect(jsonPath("$.quote.amount").value(14.0))
                .andExpect(jsonPath("$.bill.amount").value(15.0))
                .andExpect(jsonPath("$.events[0].action").value("accept"))
                .andExpect(jsonPath("$.payments",hasSize(2)))
                .andExpect(jsonPath("$.payments[0].status").value("FAILED"))
                .andExpect(jsonPath("$.payments[0].split").doesNotExist())
                .andExpect(jsonPath("$.payments[1].split.driver").value(12.0))
                .andExpect(jsonPath("$.refunds",hasSize(2)))
                .andExpect(jsonPath("$.refunds[0].paymentId").value("SUCCESS"))
                .andExpect(jsonPath("$.refunds[0].reversal.platform").value(0.4))
                .andExpect(jsonPath("$.refunds[1].reversal").doesNotExist());
        // 无报价、派单、计量或支付记录的历史订单不应冒用其他订单的快照。
        order(2,other,null,"CANCELLED",Times.startOfDay(Times.today().minusMonths(14)));
        http.perform(get("/api/admin/orders/2/trace").header("Authorization",adminToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.quote").doesNotExist())
                .andExpect(jsonPath("$.meter").doesNotExist()).andExpect(jsonPath("$.bill").doesNotExist())
                .andExpect(jsonPath("$.attempts",hasSize(0))).andExpect(jsonPath("$.events",hasSize(0)))
                .andExpect(jsonPath("$.payments",hasSize(0))).andExpect(jsonPath("$.refunds",hasSize(0)));
        http.perform(get("/api/admin/orders/3/trace").header("Authorization",adminToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void refundFiltersRespectOwnershipAndRunBeforePagination() throws Exception {
        paidOrderWithTwoRefunds();
        order(2, rider, driver, "PAID", Instant.now().minusSeconds(1));
        query(riderToken, "?status=PARTIAL_REFUND&limit=1").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value("1"))
                .andExpect(jsonPath("$.items[0].status").value("PAID"));
        query(token("history_other"), "?status=PARTIAL_REFUND").andExpect(jsonPath("$.items", hasSize(0)));
        query(driverToken, "?status=FULL_REFUND").andExpect(jsonPath("$.items", hasSize(0)));
        db.update("UPDATE money_refunds SET status='PENDING', amount=13 WHERE id='ref2'");
        query(adminToken, "?status=REFUND_PENDING").andExpect(jsonPath("$.items[0].refundedAmount").value(2));
        query(riderToken, "?status=PARTIAL_REFUND").andExpect(jsonPath("$.items", hasSize(0)));
        db.update("UPDATE money_refunds SET status='SUCCESS' WHERE id='ref2'");
        query(driverToken, "?status=FULL_REFUND").andExpect(jsonPath("$.items[0].refundedAmount").value(15));
        query(adminToken, "?status=REFUND_PENDING").andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void oneHistoryRowPerOrderEvenAfterPaymentRetryAndTwoRefunds() throws Exception {
        paidOrderWithTwoRefunds();
        query(riderToken, "?orderId=1").andExpect(jsonPath("$.items", hasSize(1)));
        query(driverToken, "/1").andExpect(jsonPath("$.order.quoteAmount").value(14.0))
                .andExpect(jsonPath("$.order.serviceType").value("ECONOMY"))
                .andExpect(jsonPath("$.order.billAmount").value(15.0))
                .andExpect(jsonPath("$.order.paymentStatus").value("SUCCESS"))
                .andExpect(jsonPath("$.order.paidAmount").value(15.0))
                .andExpect(jsonPath("$.order.refundedAmount").value(4.0))
                .andExpect(jsonPath("$.events[0].action").value("accept"));
    }

    @Test
    void onlineTimeCountsEachSecondOnceAcrossMidnightAndReconnect() {
        var day=Times.startOfDay(LocalDate.of(2026,12,21));
        String subject=Long.toString(driver);
        // 跨日、断线重连重叠、完全落在重叠区间内的短连接、尚未结束的区间。
        String insert="""
                INSERT INTO t_driver_online_duration(driver_id,session_id,started_at,ended_at,created_at)
                VALUES (?,?,?,?,CURRENT_TIMESTAMP)
                """;
        db.update(insert,subject,"night",Times.toDb(day.minusSeconds(80)),Times.toDb(day.plusSeconds(60)));
        db.update(insert,subject,"overlap",Times.toDb(day.plusSeconds(40)),Times.toDb(day.plusSeconds(100)));
        db.update(insert,subject,"nested",Times.toDb(day.plusSeconds(50)),Times.toDb(day.plusSeconds(70)));
        db.update(insert,subject,"open",Times.toDb(day.plusSeconds(120)),null);
        db.update(insert,"other","foreign",Times.toDb(day.minusSeconds(30)),null);
        assertEquals(130,durations.onlineSecondsToday(subject,day,day.plusSeconds(150)));
    }

    @Test
    void driverTodayUsesAcceptanceAndLedgerRatherThanCompletedFareTotals() throws Exception {
        Instant day = Times.startOfDay(Times.today());
        order(1, rider, driver, "ACCEPTED", day);
        db.update("INSERT INTO ride_events(order_id,actor_id,action,created_at) VALUES (1,?,'accept',?)",
                driver, Timestamp.from(day));
        db.update("""
                INSERT INTO money_ledger(owner_id,kind,delta,reference_id,created_at)
                VALUES (?,'INCOME',20,'p',?), (?,'REFUND_DEBIT',-3,'r',?),
                       (?,'WITHDRAW_HOLD',-4,'w',?), (?,'INCOME',50,'yesterday',?)
                """, driver, Timestamp.from(day), driver, Timestamp.from(day),
                driver, Timestamp.from(day), driver, Timestamp.from(day.minusSeconds(1)));
        query(riderToken, "/today").andExpect(status().isForbidden());
        http.perform(get("/api/bill/statistics").header("Authorization",driverToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.todayOrderCount").value(1))
                .andExpect(jsonPath("$.data.todayIncomeFen").value(2000))
                .andExpect(jsonPath("$.data.todayRefundFen").value(300))
                .andExpect(jsonPath("$.data.todayNetFen").value(1700))
                .andExpect(jsonPath("$.data.onlineSeconds").value(0));
        query(driverToken, "/today").andExpect(status().isOk())
                .andExpect(jsonPath("$.acceptedCount").value(1))
                .andExpect(jsonPath("$.income").value(20.0))
                .andExpect(jsonPath("$.refunds").value(3.0))
                .andExpect(jsonPath("$.netIncome").value(17.0))
                .andExpect(jsonPath("$.onlineSeconds").value(0));
    }
}
