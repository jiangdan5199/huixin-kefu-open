package com.huixin.outbound.util;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 时间工具：当日区间、时钟格式化与拨打时段判定。
 */
public final class TimeUtil {

    private static final DateTimeFormatter CLOCK_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA);
    private static final DateTimeFormatter MONTH_DAY_FORMAT = DateTimeFormatter.ofPattern("MM-dd", Locale.CHINA);
    private static final Pattern WINDOW_PATTERN = Pattern.compile(
            "(\\d{1,2}\\s*[:：]\\s*\\d{1,2})\\s*[-~～—–至]\\s*(\\d{1,2}\\s*[:：]\\s*\\d{1,2})");
    private static final int MAX_HOUR = 24;

    private TimeUtil() {
    }

    public static long now() {
        return System.currentTimeMillis();
    }

    /** 本地时区当日 00:00 的毫秒时间戳。 */
    public static long startOfToday() {
        return LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** 本地时区次日 00:00 的毫秒时间戳。 */
    public static long endOfToday() {
        return LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /** HH:mm */
    public static String formatClock(long ms) {
        return CLOCK_FORMAT.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()));
    }

    /** mm:ss */
    public static String formatDuration(int seconds) {
        int total = Math.max(0, seconds);
        int minutes = total / 60;
        int remain = total % 60;
        return String.format(Locale.CHINA, "%02d:%02d", minutes, remain);
    }

    /** 今天 HH:mm / 昨天 HH:mm / MM-dd HH:mm */
    public static String formatRelative(long ms) {
        ZonedDateTime time = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault());
        LocalDate date = time.toLocalDate();
        LocalDate today = LocalDate.now();
        String clock = CLOCK_FORMAT.format(time);
        if (date.equals(today)) {
            return "今天 " + clock;
        }
        if (date.equals(today.minusDays(1))) {
            return "昨天 " + clock;
        }
        return MONTH_DAY_FORMAT.format(time) + " " + clock;
    }

    /**
     * 判断当前时刻是否落在任一拨打时段内。
     * 支持 "09:30-12:00"、"09:30-12:00,14:00-18:30"、"09:30-12:00 / 14:00-18:30" 等写法；
     * 空时段视为全天可拨打。
     */
    public static boolean isWithinWindow(String scheduleWindow, long nowMs) {
        if (scheduleWindow == null || scheduleWindow.trim().isEmpty()) {
            return true;
        }
        List<int[]> ranges = parseWindows(scheduleWindow);
        if (ranges.isEmpty()) {
            return false;
        }
        ZonedDateTime time = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault());
        int minutes = time.getHour() * 60 + time.getMinute();
        for (int[] range : ranges) {
            if (range[0] <= range[1]) {
                if (minutes >= range[0] && minutes < range[1]) {
                    return true;
                }
            } else if (minutes >= range[0] || minutes < range[1]) {
                // 跨零点时段，如 22:00-02:00
                return true;
            }
        }
        return false;
    }

    /**
     * 下一个时段起点的毫秒时间戳；无有效时段时返回 -1。
     */
    public static long nextWindowStart(String scheduleWindow, long nowMs) {
        List<int[]> ranges = parseWindows(scheduleWindow);
        if (ranges.isEmpty()) {
            return -1;
        }
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
        long best = Long.MAX_VALUE;
        for (int dayOffset = 0; dayOffset <= 1; dayOffset++) {
            ZonedDateTime dayStart = today.plusDays(dayOffset).atStartOfDay(zone);
            for (int[] range : ranges) {
                long candidate = dayStart.plusMinutes(range[0]).toInstant().toEpochMilli();
                if (candidate >= nowMs && candidate < best) {
                    best = candidate;
                }
            }
        }
        return best == Long.MAX_VALUE ? -1 : best;
    }

    /** 非空时段串是否至少包含一个合法时间区间。 */
    public static boolean hasValidWindows(String scheduleWindow) {
        return scheduleWindow != null && !scheduleWindow.trim().isEmpty()
                && !parseWindows(scheduleWindow).isEmpty();
    }

    /**
     * 解析时段字符串为 [起, 止] 分钟对列表；支持前缀文案（如「全天 08:00-22:00」）及空格/分隔符拼接多时段。
     */
    private static List<int[]> parseWindows(String scheduleWindow) {
        List<int[]> ranges = new ArrayList<>();
        if (scheduleWindow == null || scheduleWindow.trim().isEmpty()) {
            return ranges;
        }
        Matcher matcher = WINDOW_PATTERN.matcher(scheduleWindow);
        while (matcher.find()) {
            int start = parseMinutes(matcher.group(1));
            int end = parseMinutes(matcher.group(2));
            if (start >= 0 && end >= 0 && start != end) {
                ranges.add(new int[]{start, end});
            }
        }
        return ranges;
    }

    private static int parseMinutes(String text) {
        String value = text.trim().replace('：', ':').replaceAll("\\s+", "");
        if (value.isEmpty()) {
            return -1;
        }
        String[] parts = value.split(":");
        if (parts.length < 2) {
            return -1;
        }
        try {
            int hour = Integer.parseInt(parts[0].trim());
            int minute = Integer.parseInt(parts[1].trim());
            if (minute < 0 || minute > 59 || hour < 0 || hour > MAX_HOUR) {
                return -1;
            }
            if (hour == MAX_HOUR && minute != 0) {
                return -1;
            }
            return hour * 60 + minute;
        } catch (NumberFormatException error) {
            return -1;
        }
    }
}
