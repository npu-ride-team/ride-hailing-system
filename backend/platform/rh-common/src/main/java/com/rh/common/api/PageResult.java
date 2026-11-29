package com.rh.common.api;

import java.util.List;

/**
 * 统一分页结构（service-catalog §4.3）：放在 {@code data} 内。
 *
 * <pre>{@code {"items": [], "total": 0, "page": 1, "size": 20, "hasMore": false}}</pre>
 */
public record PageResult<T>(List<T> items, long total, int page, int size, boolean hasMore) {

    public static <T> PageResult<T> of(List<T> items, long total, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = size <= 0 ? 20 : size;
        boolean hasMore = (long) safePage * safeSize < total;
        return new PageResult<>(items == null ? List.of() : items, total, safePage, safeSize, hasMore);
    }

    public static <T> PageResult<T> empty(int page, int size) {
        return of(List.of(), 0L, page, size);
    }
}
