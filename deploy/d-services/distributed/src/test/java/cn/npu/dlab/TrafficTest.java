package cn.npu.dlab;

import java.net.http.HttpClient;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TrafficTest {
    private static final String PAYMENT = """
        {"kind":"PAYMENT","referenceId":"p-1","orderId":42,"channel":"WECHAT","amountFen":2000,"status":"SUCCESS"}
        """.strip();
    private final ObjectMapper mapper = new ObjectMapper();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> fixtures = mock(ValueOperations.class);
    private final Bridge bridge = new Bridge(HttpClient.newHttpClient(), "secret", mock(Directory.class),
        new Traffic(redis, mapper), mock(Broker.class), mock(Inbox.class), mapper);

    @Test
    void independentReceiptsPassThroughUnchanged() throws Exception {
        when(redis.opsForValue()).thenReturn(fixtures);
        var refund = PAYMENT.replace("PAYMENT", "REFUND").replace("p-1", "r_2").replace("WECHAT", "ALIPAY")
            .replace("SUCCESS", "FAILED");
        when(fixtures.get("d:fixture:payments:p-1")).thenReturn(PAYMENT);
        when(fixtures.get("d:fixture:refunds:r_2")).thenReturn(refund);
        assertEquals(mapper.readTree(PAYMENT), bridge.status("secret", "payments", "p-1"));
        assertEquals(mapper.readTree(refund), bridge.status("secret", "refunds", "r_2"));
    }

    @Test
    void absentIncompleteMismatchedAndAmbiguousReceiptsStayUnknown() {
        when(redis.opsForValue()).thenReturn(fixtures);
        var unknown = mapper.createObjectNode().put("status", "UNKNOWN");
        assertEquals(unknown, bridge.status("secret", "payments", "p-1"));
        for (String bad : List.of("SUCCESS", "FAILED", "null", "\"\"", "[]", "{}", "{\"status\":\"SUCCESS\"}",
            PAYMENT + "{}", PAYMENT.replace("PAYMENT", "REFUND"), PAYMENT.replace("p-1", "other"),
            PAYMENT.replace("WECHAT", "WALLET"), PAYMENT.replace("SUCCESS", "PROCESSING"), PAYMENT.replace("2000", "0"),
            PAYMENT.replace("2000", "2000.0"), PAYMENT.replace("2000", "\"2000\""),
            PAYMENT.replace("2000", "9223372036854775808"), PAYMENT.replace("42", "-1"),
            PAYMENT.replace("\"orderId\":42,", ""), PAYMENT.replace("}", ",\"status\":\"SUCCESS\"}"),
            PAYMENT.replace("}", ",\"extra\":false}"))) {
            when(fixtures.get("d:fixture:payments:p-1")).thenReturn(bad);
            assertEquals(unknown, bridge.status("secret", "payments", "p-1"), bad);
        }
    }

    @Test
    void invalidCredentialsAndPathsNeverReadFixtures() {
        assertThrows(ResponseStatusException.class, () -> bridge.status("wrong", "payments", "p-1"));
        assertThrows(ResponseStatusException.class, () -> bridge.status("secret", "orders", "p-1"));
        assertThrows(ResponseStatusException.class, () -> bridge.status("secret", "refunds", "invalid:id"));
        verifyNoInteractions(redis);
    }
}
