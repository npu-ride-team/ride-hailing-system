package cn.npu.payment;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/** Only independent, complete external facts may resolve an uncertain transaction. */
record ChannelFact(String kind, String referenceId, long orderId, String channel, long amountFen, String status) {
    static ObjectReader reader(ObjectMapper mapper) {
        return mapper.rebuild().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build().readerFor(ChannelFact.class)
            .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    boolean valid() {
        return ("PAYMENT".equals(kind) || "REFUND".equals(kind)) && referenceId != null
            && referenceId.matches("[a-zA-Z0-9_-]{1,36}") && orderId > 0 && amountFen > 0
            && ("WECHAT".equals(channel) || "ALIPAY".equals(channel))
            && ("SUCCESS".equals(status) || "FAILED".equals(status));
    }
}
