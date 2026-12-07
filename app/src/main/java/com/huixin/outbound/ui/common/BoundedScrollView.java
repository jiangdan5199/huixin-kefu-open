package com.huixin.outbound.ui.common;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.widget.ScrollView;

import com.huixin.outbound.R;

/**
 * 底部弹窗里的滚动区：高度按内容自适应，但不超过屏幕高度的指定比例。
 *
 * <p>弹窗根布局是 {@code wrap_content}，内容一旦超过屏幕高度，底部的「保存 / 删除」按钮就会被挤出屏幕且无法滚动到。
 * 这里把滚动区的高度上限压到屏幕高度的固定比例，让底部操作区始终留在屏幕内，长内容改为在滚动区内滚动。
 */
public class BoundedScrollView extends ScrollView {

    /** 默认最多占屏幕高度的 62%。 */
    private static final float DEFAULT_MAX_RATIO = 0.62f;

    private final float maxRatio;

    public BoundedScrollView(Context context) {
        this(context, null);
    }

    public BoundedScrollView(Context context, AttributeSet attrs) {
        super(context, attrs);
        TypedArray typed = context.obtainStyledAttributes(attrs, R.styleable.BoundedScrollView);
        maxRatio = typed.getFloat(R.styleable.BoundedScrollView_maxHeightRatio, DEFAULT_MAX_RATIO);
        typed.recycle();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
            int cap = Math.min(MeasureSpec.getSize(heightMeasureSpec),
                    (int) (getResources().getDisplayMetrics().heightPixels * maxRatio));
            heightMeasureSpec = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
}
