package com.rh.common.id;

import java.security.SecureRandom;

/**
 * ULID 生成器：26 个 Crockford Base32 字符，前 48 bit 为毫秒时间戳，后 80 bit 随机。
 *
 * <p>选 ULID 而不是自增 ID 的原因：字符串 ID 对前端安全（无 JS 长整型精度问题，符合
 * service-catalog §4.1「ID 一律字符串」），且天然按时间有序，便于做派单任务/事件的
 * 分页与排序。碰撞概率在单机 30 天量级可忽略。</p>
 */
public final class Ulid {

    private static final char[] ENCODING = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object LOCK = new Object();
    private static long lastMillis = -1L;

    private Ulid() {
    }

    /** 26 位 ULID，如 {@code 01HQ8Z6K3M9V2TQ7X4B8N0C5DR}。 */
    public static String newId() {
        long millis;
        synchronized (LOCK) {
            millis = Math.max(System.currentTimeMillis(), lastMillis);
            lastMillis = millis;
        }

        byte[] data = new byte[16];
        data[0] = (byte) (millis >>> 40);
        data[1] = (byte) (millis >>> 32);
        data[2] = (byte) (millis >>> 24);
        data[3] = (byte) (millis >>> 16);
        data[4] = (byte) (millis >>> 8);
        data[5] = (byte) millis;

        byte[] tail = new byte[10];
        RANDOM.nextBytes(tail);
        System.arraycopy(tail, 0, data, 6, 10);

        return encode(data);
    }

    /** 带业务前缀的 ID，如 {@code evt_01HQ...}、{@code ord_01HQ...}。 */
    public static String newId(String prefix) {
        return (prefix == null || prefix.isEmpty()) ? newId() : prefix + "_" + newId();
    }

    private static String encode(byte[] data) {
        long hi = 0L;
        long lo = 0L;
        for (int i = 0; i < 8; i++) {
            hi = (hi << 8) | (data[i] & 0xFFL);
        }
        for (int i = 8; i < 16; i++) {
            lo = (lo << 8) | (data[i] & 0xFFL);
        }

        char[] out = new char[26];
        for (int i = 25; i >= 0; i--) {
            out[i] = ENCODING[(int) (lo & 0x1F)];
            lo = (lo >>> 5) | (hi << 59);
            hi >>>= 5;
        }
        return new String(out);
    }

    /** 从 ULID 中取毫秒时间戳；非法输入返回 -1。 */
    public static long timestampOf(String ulid) {
        if (ulid == null || ulid.length() != 26) {
            return -1L;
        }
        long value = 0L;
        for (int i = 0; i < 10; i++) {
            int digit = decode(ulid.charAt(i));
            if (digit < 0) {
                return -1L;
            }
            value = (value << 5) | digit;
        }
        return value;
    }

    private static int decode(char c) {
        for (int i = 0; i < ENCODING.length; i++) {
            if (ENCODING[i] == c) {
                return i;
            }
        }
        return -1;
    }
}
