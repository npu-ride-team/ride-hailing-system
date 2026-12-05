package com.rh.common.time;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/**
 * 全系统统一的时间口径。
 *
 * <p>约定（service-catalog §4.4）：</p>
 * <ul>
 *   <li>对外输出：RFC3339 带 +08:00 偏移，秒级精度，如 {@code 2026-11-29T10:15:52+08:00}；</li>
 *   <li>数据库存储：{@code DATETIME(3)} 存 <b>UTC</b>，避免跨时区解释歧义；</li>
 *   <li>"今日"一律按 {@code Asia/Shanghai} 计算日界，禁止用 SQL 的 {@code CURDATE()}；</li>
 *   <li>业务代码不要直接调用 {@code System.currentTimeMillis()}，用可注入的 {@link java.time.Clock}。</li>
 * </ul>
 */
public final class Times {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);

    private static final DateTimeFormatter RFC3339 =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    private Times() {
    }

    /** 当前时间（东八区偏移）。 */
    public static OffsetDateTime now() {
        return OffsetDateTime.now(ZONE);
    }

    /** 当前 UTC 时刻。 */
    public static Instant nowInstant() {
        return Instant.now();
    }

    /** RFC3339 文本，秒级精度。 */
    public static String rfc3339(OffsetDateTime time) {
        if (time == null) {
            return null;
        }
        return RFC3339.format(time.withOffsetSameInstant(OFFSET).truncatedTo(ChronoUnit.SECONDS));
    }

    public static String rfc3339(Instant instant) {
        if (instant == null) {
            return null;
        }
        return rfc3339(instant.atOffset(OFFSET));
    }

    /** 东八区的今天。 */
    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    public static LocalDate today(java.time.Clock clock) {
        return LocalDate.now(clock.withZone(ZONE));
    }

    /** 某个东八区自然日的 00:00:00 对应的 UTC 时刻。 */
    public static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(ZONE).toInstant();
    }

    /** 某个东八区自然日的次日 00:00:00 对应的 UTC 时刻（区间右开）。 */
    public static Instant endOfDayExclusive(LocalDate date) {
        return date.plusDays(1).atStartOfDay(ZONE).toInstant();
    }

    /**
     * 写库用：把时刻转成 UTC 的 LocalDateTime（对应 DATETIME(3) 列）。
     *
     * <p><b>入参为 null 时返回 null</b>（与 {@link #fromDb} 一致）。收车时 online_since 必须置空，
     * 若这里抛 NPE，会让"收车"这个最常用的动作直接 500。</p>
     */
    public static LocalDateTime toDb(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public static LocalDateTime toDb(OffsetDateTime time) {
        return time == null ? null : toDb(time.toInstant());
    }

    /** 读库用：把 DATETIME(3) 原值按 UTC 解释成 Instant。 */
    public static Instant fromDb(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    public static OffsetDateTime offsetFromDb(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC).atOffset(OFFSET);
    }

    /** 两个 UTC 时刻之间相差的整秒数；负数归零。 */
    public static long secondsBetween(Instant from, Instant to) {
        if (from == null || to == null) {
            return 0L;
        }
        long seconds = ChronoUnit.SECONDS.between(from, to);
        return Math.max(seconds, 0L);
    }
}
