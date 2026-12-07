package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.widget.TextView;

import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;

import com.huixin.outbound.R;

import java.util.Locale;

/**
 * 意向等级（A/B/C/D）展示规范：统一文案、底色与文字色，供工作台、详情、分布与拨号页复用。
 */
public final class IntentGradeChip {

    public static final String GRADE_A = "A";
    public static final String GRADE_B = "B";
    public static final String GRADE_C = "C";
    public static final String GRADE_D = "D";
    public static final String[] GRADES = {GRADE_A, GRADE_B, GRADE_C, GRADE_D};

    private static final String LABEL_UNRATED = "未评级";

    private IntentGradeChip() {
    }

    /** 归一化：接受 "A"、"a"、"A类"、"A类高意向" 等写法，无法识别返回空串。 */
    public static String normalize(String grade) {
        if (grade == null) {
            return "";
        }
        String value = grade.trim().toUpperCase(Locale.CHINA);
        if (value.isEmpty()) {
            return "";
        }
        char first = value.charAt(0);
        if (first == 'A' || first == 'B' || first == 'C' || first == 'D') {
            return String.valueOf(first);
        }
        return "";
    }

    public static String label(String grade) {
        switch (normalize(grade)) {
            case GRADE_A:
                return "A类高意向";
            case GRADE_B:
                return "B类有意向";
            case GRADE_C:
                return "C类一般";
            case GRADE_D:
                return "D类无意向";
            default:
                return LABEL_UNRATED;
        }
    }

    public static String description(String grade) {
        switch (normalize(grade)) {
            case GRADE_A:
                return "明确询价、政策或约面谈/加微信";
            case GRADE_B:
                return "有初步兴趣或约改日回拨跟进";
            case GRADE_C:
                return "接通了解，近期暂无采购计划";
            case GRADE_D:
                return "明确拒绝或无效号码";
            default:
                return "待评估意向";
        }
    }

    public static String shortLabel(String grade) {
        String value = normalize(grade);
        return value.isEmpty() ? LABEL_UNRATED : value + "类";
    }

    @DrawableRes
    public static int backgroundRes(String grade) {
        switch (normalize(grade)) {
            case GRADE_A:
                return R.drawable.bg_chip_orange;
            case GRADE_B:
                return R.drawable.bg_chip_amber;
            case GRADE_C:
                return R.drawable.bg_chip_brand;
            default:
                return R.drawable.bg_chip_neutral;
        }
    }

    @ColorRes
    public static int colorRes(String grade) {
        switch (normalize(grade)) {
            case GRADE_A:
                return R.color.semantic_orange;
            case GRADE_B:
                return R.color.semantic_amber;
            case GRADE_C:
                return R.color.brand_primary;
            case GRADE_D:
                return R.color.ink_secondary;
            default:
                return R.color.ink_muted;
        }
    }

    /** 图表用色值（十六进制 ARGB）。 */
    public static int chartColor(Context context, String grade) {
        return context.getColor(colorRes(grade));
    }

    /** 直接把一个 TextView 渲染成意向标签。 */
    public static void apply(TextView view, String grade) {
        if (view == null) {
            return;
        }
        view.setText(label(grade));
        view.setBackgroundResource(backgroundRes(grade));
        view.setTextColor(view.getContext().getColor(colorRes(grade)));
    }
}
