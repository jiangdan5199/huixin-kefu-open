package com.huixin.outbound.ui.common;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地列表分页切片与页码钳制工具，供任务、通话记录、意向与统计列表共用。
 */
public final class PageSliceHelper {

    private PageSliceHelper() {
    }

    /** 将页码限制在 [1, totalPages] 区间内。 */
    public static int clampPage(int requestedPage, int totalItems, int pageSize) {
        int safeSize = Math.max(1, pageSize);
        int totalPages = Math.max(1, (int) Math.ceil(Math.max(0, totalItems) / (double) safeSize));
        return Math.max(1, Math.min(requestedPage, totalPages));
    }

    /** 按安全页码切出当前页子列表。 */
    public static <T> List<T> slice(List<T> source, int page, int pageSize) {
        if (source == null || source.isEmpty()) {
            return new ArrayList<>();
        }
        int safeSize = Math.max(1, pageSize);
        int safePage = clampPage(page, source.size(), safeSize);
        int from = (safePage - 1) * safeSize;
        int to = Math.min(from + safeSize, source.size());
        return from >= to ? new ArrayList<>() : new ArrayList<>(source.subList(from, to));
    }
}
