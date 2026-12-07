package com.huixin.outbound.util;

import java.util.regex.Pattern;

/**
 * 号码工具：归一化、有效性判断与脱敏展示。
 */
public final class PhoneUtil {

    private static final Pattern MOBILE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");
    private static final int MIN_DIGITS = 7;
    private static final int MAX_DIGITS = 15;

    private PhoneUtil() {
    }

    /**
     * 归一化：仅保留数字（去除空格、短横线、加号与括号）。
     */
    public static String normalize(String phone) {
        if (phone == null) {
            return "";
        }
        StringBuilder digits = new StringBuilder();
        for (int index = 0; index < phone.length(); index++) {
            char c = phone.charAt(index);
            if (c >= '0' && c <= '9') {
                digits.append(c);
            }
        }
        return digits.toString();
    }

    /**
     * 有效性：7～15 位纯数字（覆盖座机与海外号码）。
     */
    public static boolean isValid(String phone) {
        String digits = normalize(phone);
        return digits.length() >= MIN_DIGITS && digits.length() <= MAX_DIGITS;
    }

    /**
     * 是否为 11 位中国大陆手机号。
     */
    public static boolean isMobile(String phone) {
        return MOBILE_PATTERN.matcher(normalize(phone)).matches();
    }

    /**
     * 脱敏展示：138****8821。
     *
     * <p>全局开关由「系统配置 → 通话质检与隐私偏好 → 手机号脱敏显示」控制，
     * 应用启动与设置变更时通过 {@link #setMaskEnabled(boolean)} 同步。
     */
    public static String mask(String phone) {
        if (!maskEnabled) {
            return phone == null ? "" : phone.trim();
        }
        String digits = normalize(phone);
        if (digits.length() < MIN_DIGITS) {
            return "***";
        }
        if (digits.length() >= 11) {
            return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
        }
        return digits.substring(0, 2) + "****" + digits.substring(digits.length() - 2);
    }

    private static volatile boolean maskEnabled = true;

    /** 同步全局脱敏开关（应用启动与设置变更时调用）。 */
    public static void setMaskEnabled(boolean enabled) {
        maskEnabled = enabled;
    }

    public static boolean isMaskEnabled() {
        return maskEnabled;
    }
}
