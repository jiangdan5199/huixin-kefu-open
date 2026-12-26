package com.huixin.outbound.service.ai;

import java.util.Calendar;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 预约回拨时间解析：把 ASR/分类器给出的自然语言时间（如「明天上午 09:30」「下午三点」）转成时间戳。
 *
 * <p>解析失败时回退为「当前时间 + 2 小时」，保证提醒不会丢失。
 */
public final class CallbackTimeParser {

    private static final Pattern CLOCK = Pattern.compile("(\\d{1,2})\\s*[:：点时]\\s*(\\d{1,2}|半|[一二两三]刻)?");
    private static final Pattern CN_CLOCK = Pattern.compile(
            "(十二|十一|十|九|八|七|六|五|四|三|二|两|一|零)\\s*[点时]\\s*(\\d{1,2}|半|[一二两三]刻|零[一二三四五六七八九]|十[一二三四五六七八九]?|[一二三四五][十]?[一二三四五六七八九]?)?");
    private static final Pattern RELATIVE_OFFSET = Pattern.compile(
            "(半|\\d{1,3}|[一二两三四五六七八九十]+)\\s*(个?小时|分钟|分)[之以]?后");
    private static final Pattern DAY_OFFSET = Pattern.compile("(今天|明天|后天|大后天)");
    private static final Pattern PERIOD = Pattern.compile("(上午|早上|凌晨|中午|下午|傍晚|晚上|夜里)");
    private static final Pattern WEEKDAY = Pattern.compile("(下下|下|本|这)?(?:周|星期)([一二三四五六日天])");

    private CallbackTimeParser() {
    }

    /** 仅当话语中包含明确的日期/星期/时段/具体时刻/相对偏移时返回 true，未确认时间（如“改天/稍后/null”）返回 false。 */
    public static boolean hasExplicitTime(String rawText) {
        if (rawText == null) {
            return false;
        }
        String text = rawText.trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text) || "none".equalsIgnoreCase(text)) {
            return false;
        }
        return RELATIVE_OFFSET.matcher(text).find()
                || DAY_OFFSET.matcher(text).find()
                || WEEKDAY.matcher(text).find()
                || PERIOD.matcher(text).find()
                || CLOCK.matcher(text).find()
                || CN_CLOCK.matcher(text).find();
    }

    public static long parse(String text, long nowMs) {
        if (text != null) {
            Matcher relMatcher = RELATIVE_OFFSET.matcher(text);
            if (relMatcher.find()) {
                long deltaMs = parseRelativeOffsetMs(relMatcher.group(1), relMatcher.group(2));
                if (deltaMs > 0L) {
                    return nowMs + deltaMs;
                }
            }
        }
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(nowMs);

        int dayOffset = 0;
        boolean hasExplicitDay = false;
        boolean hasExplicitWeekday = false;
        if (text != null) {
            Matcher dayMatcher = DAY_OFFSET.matcher(text);
            if (dayMatcher.find()) {
                hasExplicitDay = true;
                switch (dayMatcher.group(1)) {
                    case "明天":
                        dayOffset = 1;
                        break;
                    case "后天":
                        dayOffset = 2;
                        break;
                    case "大后天":
                        dayOffset = 3;
                        break;
                    default:
                        dayOffset = 0;
                        break;
                }
            } else {
                Matcher weekMatcher = WEEKDAY.matcher(text);
                if (weekMatcher.find()) {
                    hasExplicitDay = true;
                    hasExplicitWeekday = true;
                    dayOffset = computeWeekdayOffset(calendar, weekMatcher.group(1), weekMatcher.group(2));
                }
            }
        }

        int hour = -1;
        int minute = 0;
        if (text != null) {
            Matcher clockMatcher = CLOCK.matcher(text);
            if (clockMatcher.find()) {
                hour = Integer.parseInt(clockMatcher.group(1));
                minute = parseMinuteToken(clockMatcher.group(2));
            } else {
                Matcher cnMatcher = CN_CLOCK.matcher(text);
                if (cnMatcher.find()) {
                    hour = parseChineseNumber(cnMatcher.group(1));
                    minute = parseMinuteToken(cnMatcher.group(2));
                }
            }
        }

        int period = -1;
        if (text != null) {
            Matcher periodMatcher = PERIOD.matcher(text);
            if (periodMatcher.find()) {
                switch (periodMatcher.group(1)) {
                    case "上午":
                    case "早上":
                    case "凌晨":
                        period = 0;
                        break;
                    case "中午":
                    case "下午":
                    case "傍晚":
                        period = 12;
                        break;
                    case "晚上":
                    case "夜里":
                        period = 18;
                        break;
                    default:
                        period = -1;
                        break;
                }
            }
        }

        if (hour < 0) {
            if (period >= 0) {
                hour = period == 0 ? 10 : (period == 12 ? 14 : 19);
            } else if (hasExplicitDay) {
                hour = 10;
            } else {
                // 无法解析：默认 2 小时后
                return nowMs + 2 * 60 * 60 * 1000L;
            }
        } else if (period == 18 && hour == 12) {
            hour = 0;
            dayOffset += 1;
        } else if (period == 12 && hour < 12) {
            hour += 12;
        } else if (period == 18 && hour < 12) {
            hour += 12;
        } else if (period == 0 && hour == 12) {
            hour = 0;
        }

        calendar.add(Calendar.DAY_OF_YEAR, dayOffset);
        calendar.set(Calendar.HOUR_OF_DAY, Math.min(23, Math.max(0, hour)));
        calendar.set(Calendar.MINUTE, Math.min(59, Math.max(0, minute)));
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);

        long result = calendar.getTimeInMillis();
        if (result <= nowMs) {
            result += (hasExplicitWeekday ? 7L : 1L) * 24L * 60L * 60L * 1000L;
        }
        return result;
    }

    static int computeWeekdayOffset(Calendar base, String prefix, String dayChar) {
        int targetIso = weekdayToIso(dayChar);
        if (targetIso <= 0 || base == null) {
            return 0;
        }
        int todayIso = ((base.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1;
        int diff = targetIso - todayIso;
        if ("下下".equals(prefix)) {
            return diff + 14;
        }
        if ("下".equals(prefix)) {
            return diff + 7;
        }
        if (diff < 0) {
            diff += 7;
        }
        return diff;
    }

    private static int weekdayToIso(String dayChar) {
        if (dayChar == null) {
            return -1;
        }
        switch (dayChar) {
            case "一": return 1;
            case "二": return 2;
            case "三": return 3;
            case "四": return 4;
            case "五": return 5;
            case "六": return 6;
            case "日":
            case "天": return 7;
            default: return -1;
        }
    }

    /** 用于展示的兜底文案。 */
    public static String describe(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return "稍后回拨";
        }
        return rawText.trim();
    }

    private static long parseRelativeOffsetMs(String amountToken, String unitToken) {
        if (amountToken == null || unitToken == null) {
            return -1L;
        }
        boolean isHour = unitToken.contains("小时");
        if ("半".equals(amountToken)) {
            return isHour ? 30L * 60_000L : 30_000L;
        }
        int amount;
        try {
            amount = Integer.parseInt(amountToken);
        } catch (NumberFormatException ignored) {
            amount = parseChineseNumber(amountToken);
        }
        if (amount <= 0) {
            return -1L;
        }
        return amount * (isHour ? 60L * 60_000L : 60_000L);
    }

    private static int parseMinuteToken(String token) {
        if (token == null || token.trim().isEmpty()) {
            return 0;
        }
        String value = token.trim();
        if ("半".equals(value)) {
            return 30;
        }
        if ("一刻".equals(value) || "1刻".equals(value)) {
            return 15;
        }
        if ("三刻".equals(value) || "3刻".equals(value)) {
            return 45;
        }
        if ("二刻".equals(value) || "两刻".equals(value) || "2刻".equals(value)) {
            return 30;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            int parsed = parseChineseNumber(value);
            return Math.max(0, parsed);
        }
    }

    private static int parseChineseNumber(String text) {
        if (text == null || text.isEmpty()) {
            return -1;
        }
        String value = text.trim();
        if (value.equals("零")) {
            return 0;
        }
        if (value.startsWith("零") && value.length() == 2) {
            return chineseDigit(value.substring(1));
        }
        if (value.equals("十")) {
            return 10;
        }
        if (value.startsWith("十")) {
            int ones = chineseDigit(value.substring(1));
            return ones < 0 ? 10 : 10 + ones;
        }
        int tenIndex = value.indexOf('十');
        if (tenIndex > 0) {
            int tens = chineseDigit(value.substring(0, tenIndex));
            String tail = value.substring(tenIndex + 1);
            int ones = tail.isEmpty() ? 0 : chineseDigit(tail);
            if (tens > 0 && ones >= 0) {
                return tens * 10 + ones;
            }
        }
        return chineseDigit(value);
    }

    private static int chineseDigit(String ch) {
        switch (ch) {
            case "一":
                return 1;
            case "二":
            case "两":
                return 2;
            case "三":
                return 3;
            case "四":
                return 4;
            case "五":
                return 5;
            case "六":
                return 6;
            case "七":
                return 7;
            case "八":
                return 8;
            case "九":
                return 9;
            default:
                return -1;
        }
    }
}
