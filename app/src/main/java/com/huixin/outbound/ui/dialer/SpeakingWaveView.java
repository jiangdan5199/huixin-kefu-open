package com.huixin.outbound.ui.dialer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;

import com.huixin.outbound.R;

/**
 * 说话状态声波指示：5 根竖条，有人说话时起伏动画，静默时保持平直。
 */
public class SpeakingWaveView extends LinearLayout {

    private static final int BAR_COUNT = 5;
    private static final int BAR_WIDTH_DP = 4;
    private static final int BAR_GAP_DP = 3;
    private static final int MIN_HEIGHT_DP = 4;
    private static final int MAX_HEIGHT_DP = 20;
    private static final long DURATION_MS = 900L;

    private final View[] bars = new View[BAR_COUNT];
    private ValueAnimator animator;
    private boolean speaking;

    public SpeakingWaveView(Context context) {
        this(context, null);
    }

    public SpeakingWaveView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SpeakingWaveView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        int width = dp(BAR_WIDTH_DP);
        int gap = dp(BAR_GAP_DP);
        int minHeight = dp(MIN_HEIGHT_DP);
        int maxHeight = dp(MAX_HEIGHT_DP);
        float minScale = dp(MIN_HEIGHT_DP) / (float) Math.max(1, maxHeight);
        for (int index = 0; index < BAR_COUNT; index++) {
            View bar = new View(context);
            bar.setBackgroundResource(R.drawable.bg_wave_bar);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, maxHeight);
            params.setMarginStart(index == 0 ? 0 : gap);
            bar.setLayoutParams(params);
            bar.setPivotY(maxHeight * 0.5f);
            bar.setScaleY(minScale);
            addView(bar);
            bars[index] = bar;
        }
    }

    /** 切换说话态；状态未变化且动画正常运行时不做任何事。 */
    public void setSpeaking(boolean value) {
        if (speaking == value) {
            if (value && animator == null && isAttachedToWindow()) {
                startAnimation();
            }
            return;
        }
        speaking = value;
        if (value) {
            startAnimation();
        } else {
            stopAnimation();
            applyHeights(0f);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (speaking && animator == null) {
            startAnimation();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnimation();
        super.onDetachedFromWindow();
    }

    private void startAnimation() {
        stopAnimation();
        animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2));
        animator.setDuration(DURATION_MS);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.addUpdateListener(animation -> applyHeights((Float) animation.getAnimatedValue()));
        animator.start();
    }

    private void stopAnimation() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    private void applyHeights(float phase) {
        float max = Math.max(1, dp(MAX_HEIGHT_DP));
        float minScale = dp(MIN_HEIGHT_DP) / max;
        for (int index = 0; index < bars.length; index++) {
            float wave = speaking ? (0.5f + 0.5f * (float) Math.sin(phase + index * 0.9f)) : 0f;
            float scale = minScale + (1f - minScale) * wave;
            bars[index].setScaleY(scale);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
