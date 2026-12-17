package com.huixin.outbound.ui.workbench;

import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;

import com.huixin.outbound.R;
import com.huixin.outbound.service.call.TranscriptLine;

/**
 * 转写关键节点标记（询价 / 异议 / 知识库命中 / 高意向 / 敏感词）的展示规范。
 */
public final class MarkerLabels {

    private MarkerLabels() {
    }

    public static String label(String marker) {
        if (marker == null) {
            return "";
        }
        switch (marker) {
            case TranscriptLine.MARKER_PRICE:
                return "询价";
            case TranscriptLine.MARKER_OBJECTION:
                return "异议";
            case TranscriptLine.MARKER_KB_HIT:
                return "知识库命中";
            case TranscriptLine.MARKER_HIGH_INTENT:
                return "高意向";
            case TranscriptLine.MARKER_SENSITIVE:
                return "敏感词";
            case TranscriptLine.MARKER_FILLER:
                return "垫场过渡";
            default:
                return "";
        }
    }

    public static boolean isSensitive(String marker) {
        return TranscriptLine.MARKER_SENSITIVE.equals(marker);
    }

    @DrawableRes
    public static int backgroundRes(String marker) {
        if (marker == null) {
            return R.drawable.bg_chip_neutral;
        }
        switch (marker) {
            case TranscriptLine.MARKER_PRICE:
                return R.drawable.bg_chip_amber;
            case TranscriptLine.MARKER_KB_HIT:
                return R.drawable.bg_chip_brand;
            case TranscriptLine.MARKER_HIGH_INTENT:
                return R.drawable.bg_chip_orange;
            case TranscriptLine.MARKER_SENSITIVE:
                return R.drawable.bg_chip_danger;
            default:
                return R.drawable.bg_chip_neutral;
        }
    }

    @ColorRes
    public static int colorRes(String marker) {
        if (marker == null) {
            return R.color.ink_secondary;
        }
        switch (marker) {
            case TranscriptLine.MARKER_PRICE:
                return R.color.semantic_amber;
            case TranscriptLine.MARKER_KB_HIT:
                return R.color.brand_primary;
            case TranscriptLine.MARKER_HIGH_INTENT:
                return R.color.semantic_orange;
            case TranscriptLine.MARKER_SENSITIVE:
                return R.color.semantic_danger;
            default:
                return R.color.ink_secondary;
        }
    }
}
