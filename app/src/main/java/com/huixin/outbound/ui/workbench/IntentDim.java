package com.huixin.outbound.ui.workbench;

/**
 * 单个意向评分维度（来自 call_attempts.dimsJson）。
 */
public class IntentDim {

    public final String label;
    public final int score;

    public IntentDim(String label, int score) {
        this.label = label == null ? "" : label;
        this.score = Math.max(0, Math.min(100, score));
    }
}
