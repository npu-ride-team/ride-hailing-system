package cn.npu.dlab;

import java.time.Duration;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

@Component
class Traffic {
    private static final DefaultRedisScript<Long> LIMIT = new DefaultRedisScript<>("""
        local n = redis.call('incr', KEYS[1])
        if n == 1 then redis.call('pexpire', KEYS[1], 10000) end
        return n
        """, Long.class);
    private final StringRedisTemplate redis;
    private final ObjectReader receipts;

    Traffic(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.receipts = mapper.readerFor(JsonNode.class).with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    // The fixture represents independent channel evidence. Never fill a missing field from the query.
    JsonNode channelResult(String kind, String id) {
        String result = redis.opsForValue().get("d:fixture:" + kind + ":" + id);
        if (result != null && result.length() <= 4096) {
            try {
                JsonNode fact = receipts.readValue(result);
                if (matches(fact, kind, id)) {
                    return fact;
                }
            } catch (JsonProcessingException malformed) {
                // Incomplete or ambiguous evidence keeps the transaction open.
            }
        }
        return JsonNodeFactory.instance.objectNode().put("status", "UNKNOWN");
    }

    private static boolean matches(JsonNode fact, String kind, String id) {
        if (!fact.isObject() || fact.size() != 6) {
            return false;
        }
        String operation = fact.path("kind").textValue();
        String channel = fact.path("channel").textValue();
        String status = fact.path("status").textValue();
        return (("payments".equals(kind) && "PAYMENT".equals(operation))
            || ("refunds".equals(kind) && "REFUND".equals(operation)))
            && id.equals(fact.path("referenceId").textValue()) && positiveLong(fact.path("orderId"))
            && positiveLong(fact.path("amountFen")) && ("ALIPAY".equals(channel) || "WECHAT".equals(channel))
            && ("SUCCESS".equals(status) || "FAILED".equals(status));
    }

    private static boolean positiveLong(JsonNode field) {
        return field.isIntegralNumber() && field.canConvertToLong() && field.longValue() > 0;
    }

    boolean allow(String operation, long actor, int limit) {
        Long count = redis.execute(LIMIT, List.of("d:window:" + operation + ":" + actor));
        return count != null && count <= limit;
    }

    // Only the fixed, non-personal fixture is cacheable. Never cache prices, identity or balances.
    String cachedRoute() {
        return redis.opsForValue().get("d:fixture:demo-route");
    }

    void cacheRoute(String route) {
        redis.opsForValue().set("d:fixture:demo-route", route, Duration.ofSeconds(5));
    }
}
