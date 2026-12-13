package cn.npu.payment;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static cn.npu.payment.Store.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.HttpStatus.*;

/** The simulated channel signs the exact request bytes, independently of user sessions. */
@RestController
class ChannelCallback {
    private static final int MAX_BYTES = 4096;
    private final byte[] secret;
    private final ObjectReader reader;
    private final Store store;
    private final Funds funds;
    private final TransactionTemplate transactions;

    ChannelCallback(@Value("${D_CALLBACK_SECRET:}") String secret, ObjectMapper mapper,
                    Store store, Funds funds, TransactionTemplate transactions) {
        this.secret = secret.isBlank() ? new byte[0] : secret.getBytes(UTF_8);
        this.reader = mapper.readerFor(Notice.class)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.store = store;
        this.funds = funds;
        this.transactions = transactions;
    }

    private record Notice(String kind, String referenceId, long orderId, String channel, long amountFen, String status) {
        boolean valid() {
            return ("PAYMENT".equals(kind) || "REFUND".equals(kind))
                    && referenceId != null && referenceId.matches("[a-zA-Z0-9_-]{1,36}")
                    && orderId > 0 && amountFen > 0
                    && ("WECHAT".equals(channel) || "ALIPAY".equals(channel))
                    && ("SUCCESS".equals(status) || "FAILED".equals(status));
        }
    }

    @PostMapping(path = "/api/finance/channel/callback", consumes = "application/json")
    Map<String, Boolean> receive(
            @RequestHeader(value = "X-Callback-Timestamp", defaultValue = "") String timestamp,
            @RequestHeader(value = "X-Callback-Id", defaultValue = "") String eventId,
            @RequestHeader(value = "X-Callback-Signature", defaultValue = "") String signature,
            HttpServletRequest request) throws IOException, GeneralSecurityException {
        require(secret.length >= 32, SERVICE_UNAVAILABLE, "模拟渠道回调未启用");
        require(timestamp.matches("[0-9]{1,12}") && eventId.matches("[a-zA-Z0-9_-]{1,80}")
                && signature.matches("[0-9a-fA-F]{64}"), UNAUTHORIZED, "回调签名无效");
        long age = Instant.now().getEpochSecond() - Long.parseLong(timestamp);
        require(Math.abs(age) <= 300, UNAUTHORIZED, "回调时间超出允许范围");
        byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
        require(body.length <= MAX_BYTES, PAYLOAD_TOO_LARGE, "回调内容过长");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        mac.update((timestamp + "." + eventId + ".").getBytes(UTF_8));
        require(MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(signature)),
                UNAUTHORIZED, "回调签名无效");

        Notice notice;
        try {
            notice = reader.readValue(body);
        } catch (IOException invalid) {
            throw new ResponseStatusException(BAD_REQUEST, "回调格式无效");
        }
        require(notice != null && notice.valid(), BAD_REQUEST, "回调字段无效");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        boolean duplicate = transactions.execute(tx -> apply(eventId.getBytes(UTF_8), digest, notice));
        return Map.of("duplicate", duplicate);
    }

    private boolean apply(byte[] eventId, String digest, Notice notice) {
        // The unique receipt and the financial changes commit together. A rejected
        // notification rolls back its receipt so a corrected delivery can retry.
        try {
            store.db.update("""
                    INSERT INTO channel_callbacks(event_id, body_sha256, kind, reference_id, received_at)
                    VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP(3))
                    """, eventId, digest, notice.kind(), notice.referenceId());
        } catch (DuplicateKeyException replay) {
            String original = store.db.queryForObject(
                    "SELECT body_sha256 FROM channel_callbacks WHERE event_id=?", String.class, eventId);
            conflict(digest.equals(original), "回调事件号已用于不同内容");
            return true;
        }

        boolean payment = notice.kind().equals("PAYMENT");
        var row = store.one(payment
                ? "SELECT id, order_id, channel, amount_fen FROM payments WHERE id=?"
                : """
                  SELECT r.id, r.order_id, p.channel, r.amount_fen
                  FROM refunds r JOIN payments p ON p.id=r.payment_id AND p.order_id=r.order_id
                  WHERE r.id=?
                  """, notice.referenceId());
        conflict(notice.referenceId().equals(row.get("id")) && notice.orderId() == number(row, "orderId")
                && notice.channel().equals(row.get("channel")) && notice.amountFen() == number(row, "amountFen"),
                "回调与原业务单不匹配");
        boolean approved = notice.status().equals("SUCCESS");
        if (payment) funds.resolvePayment(notice.referenceId(), approved, "CALLBACK", null);
        else funds.resolveRefund(notice.referenceId(), approved, "CALLBACK", null);
        return false;
    }
}
