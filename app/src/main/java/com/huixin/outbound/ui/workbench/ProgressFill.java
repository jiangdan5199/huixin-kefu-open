package com.huixin.outbound.ui.workbench;

import android.view.View;
import android.widget.LinearLayout;

/**
 * 权重式进度条：填充段与留白段按百分比分配 weight，避免在未测量时计算像素宽度。
 */
public final class ProgressFill {

    private static final int TOTAL = 100;

    private ProgressFill() {
    }

    /**
     * @param fill    填充段
     * @param rest    留白段
     * @param percent 0~100
     */
    public static void apply(View fill, View rest, int percent) {
        if (fill == null || rest == null) {
            return;
        }
        int value = Math.max(0, Math.min(TOTAL, percent));
        setWeight(fill, value);
        setWeight(rest, TOTAL - value);
    }

    private static void setWeight(View view, int weight) {
        if (!(view.getLayoutParams() instanceof LinearLayout.LayoutParams)) {
            return;
        }
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) view.getLayoutParams();
        if (params.weight == weight) {
            return;
        }
        params.weight = weight;
        view.setLayoutParams(params);
    }
}
