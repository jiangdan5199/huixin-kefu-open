package com.huixin.outbound.util;

import java.util.Locale;

/**
 * 展示格式化工具。
 */
public final class FormatUtil {

    private static final String DASH = "—";
    private static final long KB = 1024L;
    private static final long MB = KB * 1024L;
    private static final long GB = MB * 1024L;

    private FormatUtil() {
    }

    /**
     * 百分比，例如 68%。
     */
    public static String percent(int part, int total) {
        if (total <= 0) {
            return "0%";
        }
        int value = Math.round(part * 100f / total);
        if (value < 0) {
            value = 0;
        }
        if (value > 100) {
            value = 100;
        }
        return value + "%";
    }

    /**
     * 文件大小，例如 1.2 MB。
     */
    public static String fileSize(long bytes) {
        if (bytes < 0) {
            return "0 B";
        }
        if (bytes < KB) {
            return bytes + " B";
        }
        if (bytes < MB) {
            return String.format(Locale.CHINA, "%.1f KB", bytes / (double) KB);
        }
        if (bytes < GB) {
            return String.format(Locale.CHINA, "%.1f MB", bytes / (double) MB);
        }
        return String.format(Locale.CHINA, "%.2f GB", bytes / (double) GB);
    }

    /**
     * 空值占位：null 或空白返回「—」。
     */
    public static String orDash(String value) {
        if (value == null || value.trim().isEmpty()) {
            return DASH;
        }
        return value;
    }
}
