package com.rh.map.infra.client;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * 高德「数字签名」计算：把参数按 key 升序拼成 {@code k=v&k=v} 后直接拼接私钥，取 MD5 小写十六进制。
 *
 * <p>只有在控制台开启了「数字签名」时才需要；未配置私钥则不加 {@code sig} 参数。
 * 私钥只从环境变量注入，日志中绝不打印私钥或 sig。</p>
 */
public final class AmapSigner {

    private AmapSigner() {
    }

    public static String sign(Map<String, String> params, String privateKey) {
        if (privateKey == null || privateKey.isBlank()) {
            return null;
        }
        TreeMap<String, String> sorted = new TreeMap<>(params);
        sorted.remove("sig");
        StringJoiner joiner = new StringJoiner("&");
        sorted.forEach((key, value) -> {
            if (value != null && !value.isEmpty()) {
                joiner.add(key + "=" + value);
            }
        });
        String raw = joiner + privateKey;
        return md5Hex(raw);
    }

    private static String md5Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("MD5 不可用", ex);
        }
    }
}
