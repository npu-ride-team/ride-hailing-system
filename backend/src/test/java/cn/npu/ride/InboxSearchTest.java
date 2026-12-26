package cn.npu.ride;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:inbox_search;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1"})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
class InboxSearchTest {
    @Autowired
    AuthService auth;
    @Autowired
    Inbox inbox;
    @Autowired
    OrderJournal journal;
    @Autowired
    FinanceService finance;
    @Autowired
    JdbcTemplate db;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    private final String password = UUID.randomUUID().toString();
    private AuthService.User passenger, other, admin;
    private String token;

    @BeforeAll
    void users() {
        passenger = auth.register("inbox_rider", password, "PASSENGER");
        other = auth.register("inbox_other", password, "DRIVER");
        auth.bootstrapAdmin("inbox_admin", password);
        admin = auth.user("Bearer " + auth.login("inbox_admin", password).get("token"));
        token = "Bearer " + auth.login(passenger.username(), password).get("token");
    }

    private JsonNode call(MockHttpServletRequestBuilder request) throws Exception {
        var response =
            mvc.perform(request.header("Authorization", token)).andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    private MockHttpServletRequestBuilder search(String q, String category) {
        return get("/api/inbox").param("q", q).param("category", category);
    }

    private MockHttpServletRequestBuilder through(long id, String q, String category) {
        return post("/api/inbox/{id}/read", id).param("through", "true").param("q", q).param("category", category);
    }

    @Test
    void classifiesExistingSourcesAndSearchesTopicBodyAndOrderNumber() throws Exception {
        db.update("""
            INSERT INTO ride_orders(id,passenger_id,city,origin_name,destination_name,distance_km,amount,status)
            VALUES (81357,?,'西安','钟楼','南门',2,10,'WAITING')
            """, passenger.id());
        journal.record(81357, passenger.id(), "CREATE", null, null);
        journal.record(81357, passenger.id(), "request-payment", "FINISHED", null);
        auth.updateNickname(passenger, "出行乘客");
        finance.topup(admin, passenger.id(), new BigDecimal("50.00"), "inbox-demo", password);
        inbox.send(passenger.id(), "支付成功", "已完成教学支付", 81357L);
        inbox.send(passenger.id(), "客服回复", "工单已处理", null);
        var page = call(search("  135  ", "WALLET"));
        assertEquals(6, page.get("unread").asInt());
        assertEquals(2, page.get("matchedUnread").asInt());
        assertEquals("支付成功", page.at("/items/0/topic").asText());
        assertEquals("WALLET", page.at("/items/0/category").asText());
        assertEquals("账单", page.at("/items/1/topic").asText());
        assertEquals("TRIP", call(search("叫车", "TRIP")).at("/items/0/category").asText());
        assertEquals("个人资料", call(search("昵称", "ACCOUNT")).at("/items/0/topic").asText());
        assertEquals("余额变动", call(search("余额变", "WALLET")).at("/items/0/topic").asText());
        assertEquals("NOTICE", call(search("", "NOTICE")).at("/items/0/category").asText());
        assertEquals(6, call(get("/api/inbox")).get("matchedUnread").asInt());
        inbox.send(passenger.id(), "预约未发单", "请重新叫车", null);
        inbox.send(passenger.id(), "客服回复", "工单 #3 有新回复", 81357L);
        assertEquals(1, call(search("预约", "TRIP")).get("matchedUnread").asInt());
        assertEquals(2, call(search("客服", "NOTICE")).get("matchedUnread").asInt());
    }

    @Test
    void throughOnlyMarksMatchesAtOrBelowTheOriginalCursorAcrossPages() throws Exception {
        inbox.send(other.id(), "退款成功", "本单已退", 601L);
        inbox.send(passenger.id(), "售后回复", "本单已退", 601L);
        inbox.send(passenger.id(), "余额变动", "已充值", null);
        for (int i = 0; i < 53; i++) {
            inbox.send(passenger.id(), "退款成功", "本单已退", 601L + i);
        }
        var first = call(search("已退", "WALLET").param("size", "50"));
        assertTrue(first.get("more").asBoolean());
        assertEquals(50, first.get("items").size());
        long newest = first.at("/items/0/id").asLong();
        long cursor = first.at("/items/49/id").asLong();
        inbox.send(passenger.id(), "退款成功", "本单已退", 700L);
        var next = call(search("已退", "WALLET").param("before", Long.toString(cursor)).param("unread", "true"));
        assertEquals(3, next.get("items").size());
        assertFalse(next.get("more").asBoolean());
        assertEquals(56, next.get("unread").asInt());
        assertEquals(54, next.get("matchedUnread").asInt());
        assertEquals(53, call(through(newest, " 已退 ", "WALLET")).get("count").asInt());
        assertEquals(0, call(through(newest, "已退", "WALLET")).get("count").asInt());
        var left = call(search("已退", "WALLET").param("unread", "true"));
        assertEquals(3, left.get("unread").asInt());
        assertEquals(1, left.get("matchedUnread").asInt());
        assertEquals(700, left.at("/items/0/order_id").asLong());
        assertEquals(1L, inbox.page(other.id(), null, true, 10).get("unread"));
        assertEquals(1, call(search("已退", "TRIP")).get("matchedUnread").asInt());
        assertEquals(1, call(search("充值", "WALLET")).get("matchedUnread").asInt());
    }

    @Test
    void exactOrderFilterIntersectsKeywordCategoryAndOwnerAcrossPagesAndBulkRead() throws Exception {
        inbox.send(other.id(), "退款成功", "本单已退", 12L);
        inbox.send(passenger.id(), "退款成功", "本单已退", 123L);
        inbox.send(passenger.id(), "退款成功", "订单12已退", null);
        inbox.send(passenger.id(), "退款成功", "订单12已退", 98L);
        inbox.send(passenger.id(), "售后回复", "本单已退", 12L);
        inbox.send(passenger.id(), "账单", "付款完成", 12L);
        inbox.send(passenger.id(), "退款成功", "首笔已退", 12L);
        inbox.send(passenger.id(), "退款成功", "次笔已退", 12L);

        var keyword = call(search("12", "ALL"));
        assertFalse(keyword.has("orderId"));
        assertEquals(7, keyword.get("matchedUnread").asInt());
        var exact = call(get("/api/inbox").param("orderId", "0012"));
        assertEquals("12", exact.get("orderId").textValue());
        assertEquals(4, exact.get("matchedUnread").asInt());
        assertEquals(4, exact.get("items").size());
        for (var item : exact.get("items")) {
            assertEquals(12L, item.get("order_id").asLong());
        }

        var first = call(search("已退", "WALLET").param("orderId", "12").param("size", "1"));
        assertTrue(first.get("more").asBoolean());
        assertEquals(2, first.get("matchedUnread").asInt());
        assertEquals("次笔已退", first.at("/items/0/content").asText());
        long newest = first.at("/items/0/id").asLong();
        inbox.send(passenger.id(), "退款成功", "末笔已退", 12L);
        var next = call(search("已退", "WALLET").param("orderId", "12").param("before", Long.toString(newest))
            .param("unread", "true"));
        assertEquals(8, next.get("unread").asInt());
        assertEquals(3, next.get("matchedUnread").asInt());
        assertEquals(1, next.get("items").size());
        assertEquals("首笔已退", next.at("/items/0/content").asText());
        assertFalse(next.get("more").asBoolean());

        assertEquals(2, call(through(newest, "已退", "WALLET").param("orderId", "12")).get("count").asInt());
        var left = call(search("已退", "WALLET").param("orderId", "12").param("unread", "true"));
        assertEquals(6, left.get("unread").asInt());
        assertEquals(1, left.get("matchedUnread").asInt());
        assertEquals("末笔已退", left.at("/items/0/content").asText());
        assertEquals(3, call(get("/api/inbox").param("orderId", "12")).get("matchedUnread").asInt());
        assertEquals(1L, inbox.page(other.id(), null, true, 10).get("unread"));
        var single = post("/api/inbox/{id}/read", left.at("/items/0/id").asLong()).param("orderId", "98");
        assertEquals(1, call(single).get("count").asInt());
    }

    @Test
    void rejectsInvalidOrderFiltersWithoutFallingBackToAllMessages() throws Exception {
        inbox.send(passenger.id(), "订单提醒", "请留意", 12L);
        inbox.send(passenger.id(), "客服回复", "已处理", null);
        var page = call(get("/api/inbox"));
        long id = page.at("/items/0/id").asLong();
        for (String[] values : new String[][] {{""}, {" "}, {"abc"}, {"-1"}, {"+1"}, {"0"}, {"1.2"}, {"12", "12"},
            {"12", ""}, {"12,34"}, {"9223372036854775808"}}) {
            for (var request : new MockHttpServletRequestBuilder[] {get("/api/inbox"), through(id, "", "ALL")}) {
                mvc.perform(request.header("Authorization", token).param("orderId", values))
                    .andExpect(status().isBadRequest());
            }
        }
        mvc.perform(through(id, "", "ALL").header("Authorization", token).param("orderId[]", "12"))
            .andExpect(status().isBadRequest());
        String max = Long.toString(Long.MAX_VALUE);
        var empty = call(get("/api/inbox").param("orderId", max));
        assertEquals(max, empty.get("orderId").textValue());
        assertEquals(0, empty.get("items").size());
        assertEquals(0, empty.get("matchedUnread").asInt());
        assertEquals(2, empty.get("unread").asInt());
        assertEquals(0, call(through(id, "", "ALL").param("orderId", max)).get("count").asInt());
    }

    @Test
    void queryAndBulkReadTreatWildcardsAndEscapeCharactersLiterally() throws Exception {
        inbox.send(passenger.id(), "账号安全", "AAB100次", null);
        inbox.send(passenger.id(), "个人资料", "A_B100%!\\", null);
        var original = call(get("/api/inbox"));
        long id = original.at("/items/0/id").asLong();
        for (String q : new String[] {"%", "_", "!", "\\", "_B100%!\\"}) {
            var result = call(search(q, "ALL"));
            assertEquals(1, result.get("items").size(), q);
            assertEquals(id, result.at("/items/0/id").asLong());
        }
        assertEquals(1, call(through(id, "_B100%!\\", "ALL")).get("count").asInt());
        assertEquals(1, call(search("", "ALL")).get("unread").asInt());
        assertEquals(0, call(search("无匹配", "ALL")).get("matchedUnread").asInt());
    }

    @Test
    void validatesFiltersAndKeepsSingleReadAndLegacyCallsScopedToOwner() throws Exception {
        inbox.send(passenger.id(), "资质审核", "审核已通过", null);
        inbox.send(passenger.id(), "运营资格", "已恢复运营资格", null);
        inbox.send(passenger.id(), "车辆档案", "请核对车辆", null);
        var page = call(search("   ", "ACCOUNT"));
        assertEquals(3, page.get("matchedUnread").asInt());
        long id = page.at("/items/0/id").asLong();
        assertEquals(0, inbox.read(other.id(), id, false));
        String limit = "行".repeat(64);
        assertEquals(0, call(search("  " + limit + "  ", "ALL")).get("matchedUnread").asInt());
        for (var request : new MockHttpServletRequestBuilder[] {search(limit + "程", "ALL"),
            through(id, limit + "程", "ALL"), search("", "INVALID"), through(id, "", "INVALID")}) {
            mvc.perform(request.header("Authorization", token)).andExpect(status().isBadRequest());
        }
        assertEquals(1, call(post("/api/inbox/{id}/read", id)).get("count").asInt());
        assertEquals(0, inbox.read(passenger.id(), id, false));
        assertEquals(2, call(post("/api/inbox/{id}/read", id).param("through", "true")).get("count").asInt());
        assertEquals(0, call(get("/api/inbox").param("unread", "true")).get("items").size());
    }
}
