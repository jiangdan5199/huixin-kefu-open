package com.huixin.outbound.ui.dialer;

import android.content.Context;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.huixin.outbound.R;
import com.huixin.outbound.service.call.TranscriptLine;
import com.huixin.outbound.ui.workbench.MarkerLabels;

import java.util.ArrayList;
import java.util.List;

/**
 * 实况页「已识别信号」标签：从转写关键节点标记派生（询价 / 异议 / 知识库命中 / 高意向 / 敏感词）。
 */
final class LiveTagBinder {

    private List<String> lastTags = new ArrayList<>();

    /**
     * 刷新标签行。
     *
     * @return 标签数量是否发生变化
     */
    boolean bind(Context context, View scroll, LinearLayout row, List<TranscriptLine> lines) {
        List<String> tags = new ArrayList<>();
        if (lines != null) {
            for (TranscriptLine line : lines) {
                if (line == null || !line.hasMarker()) {
                    continue;
                }
                String label = MarkerLabels.label(line.marker);
                if (!label.isEmpty() && !tags.contains(label)) {
                    tags.add(label);
                }
            }
        }
        if (tags.equals(lastTags)) {
            return false;
        }
        lastTags = new ArrayList<>(tags);
        row.removeAllViews();
        scroll.setVisibility(tags.isEmpty() ? View.GONE : View.VISIBLE);
        int gap = dp(context, 6);
        for (String tag : tags) {
            TextView chip = new TextView(context);
            chip.setText(tag);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setTextColor(context.getColor(R.color.ink_secondary));
            chip.setBackgroundResource(MarkerLabels.backgroundRes(markerOf(tag)));
            chip.setPadding(dp(context, 8), dp(context, 3), dp(context, 8), dp(context, 3));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMarginStart(gap);
            chip.setLayoutParams(params);
            row.addView(chip);
        }
        return true;
    }

    void reset() {
        lastTags = new ArrayList<>();
    }

    private static String markerOf(String label) {
        if ("询价".equals(label)) {
            return TranscriptLine.MARKER_PRICE;
        }
        if ("异议".equals(label)) {
            return TranscriptLine.MARKER_OBJECTION;
        }
        if ("知识库命中".equals(label)) {
            return TranscriptLine.MARKER_KB_HIT;
        }
        if ("高意向".equals(label)) {
            return TranscriptLine.MARKER_HIGH_INTENT;
        }
        if ("垫场过渡".equals(label)) {
            return TranscriptLine.MARKER_FILLER;
        }
        return TranscriptLine.MARKER_SENSITIVE;
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
