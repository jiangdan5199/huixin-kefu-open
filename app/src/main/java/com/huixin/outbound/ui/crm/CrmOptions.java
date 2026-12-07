package com.huixin.outbound.ui.crm;

import android.content.Context;
import android.widget.TextView;

import com.huixin.outbound.R;

import java.util.Locale;

/**
 * 客户选项与意向等级展示：统一从字符串数组读取选项，并负责「选项文案 ↔ A/B/C/D 等级码」的换算。
 */
public final class CrmOptions {

    public static final String GRADE_A = "A";
    public static final String GRADE_B = "B";
    public static final String GRADE_C = "C";
    public static final String GRADE_D = "D";

    private CrmOptions() {
    }

    public static String[] gradeOptions(Context context) {
        return context.getResources().getStringArray(R.array.crm_intent_grade_options);
    }

    public static String[] followStatusOptions(Context context) {
        return context.getResources().getStringArray(R.array.crm_follow_status_options);
    }

    /** 从选项文案中提取等级码（A/B/C/D），无法识别时返回空串。 */
    public static String gradeCodeOf(String text) {
        if (text == null) {
            return "";
        }
        String value = text.trim().toUpperCase(Locale.CHINA);
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if (c == 'A' || c == 'B' || c == 'C' || c == 'D') {
                return String.valueOf(c);
            }
        }
        return "";
    }

    /** 等级码对应的展示文案，例如 A类。 */
    public static String gradeLabel(String code) {
        String value = code == null ? "" : code.trim().toUpperCase(Locale.CHINA);
        if (value.isEmpty()) {
            return "未分级";
        }
        return value + "类";
    }

    /** 新建客户时的默认等级：优先 B 类，否则取选项数组中的第一个可识别等级。 */
    public static String defaultGrade(Context context) {
        String[] options = gradeOptions(context);
        for (String option : options) {
            if (GRADE_B.equals(gradeCodeOf(option))) {
                return GRADE_B;
            }
        }
        for (String option : options) {
            String code = gradeCodeOf(option);
            if (!code.isEmpty()) {
                return code;
            }
        }
        return GRADE_B;
    }

    /** 等级码对应的完整文案（与设计稿徽标一致），例如 A类高意向。 */
    public static String gradeFullLabel(String code) {
        String value = code == null ? "" : code.trim().toUpperCase(Locale.CHINA);
        switch (value) {
            case GRADE_A:
                return "A类高意向";
            case GRADE_B:
                return "B类有意向";
            case GRADE_C:
                return "C类一般";
            case GRADE_D:
                return "D类无意向";
            default:
                return "未分级";
        }
    }

    /** 按等级码渲染意向 chip（短文案，用于列表行）。 */
    public static void applyGradeChip(TextView view, String code) {
        applyGradeBadge(view, code, false);
    }

    /**
     * 按等级码渲染意向徽标：配色与设计稿一致（A 橙红 / B 琥珀 / C 品牌蓝 / D 中性灰）。
     *
     * @param fullLabel true 使用「A类高意向」完整文案，false 使用「A类」短文案
     */
    public static void applyGradeBadge(TextView view, String code, boolean fullLabel) {
        String value = code == null ? "" : code.trim().toUpperCase(Locale.CHINA);
        int backgroundRes;
        int colorRes;
        switch (value) {
            case GRADE_A:
                backgroundRes = R.drawable.bg_chip_intent_a;
                colorRes = R.color.intent_a_text;
                break;
            case GRADE_B:
                backgroundRes = R.drawable.bg_chip_intent_b;
                colorRes = R.color.intent_b_text;
                break;
            case GRADE_C:
                backgroundRes = R.drawable.bg_chip_intent_c;
                colorRes = R.color.intent_c_text;
                break;
            case GRADE_D:
                backgroundRes = R.drawable.bg_chip_intent_d;
                colorRes = R.color.intent_d_text;
                break;
            default:
                backgroundRes = R.drawable.bg_chip_intent_d;
                colorRes = R.color.intent_d_text;
                break;
        }
        view.setText(fullLabel ? gradeFullLabel(value) : gradeLabel(value));
        view.setBackgroundResource(backgroundRes);
        view.setTextColor(view.getContext().getColor(colorRes));
    }
}
