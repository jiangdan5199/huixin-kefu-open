package com.huixin.outbound.ui.common;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import com.huixin.outbound.R;

/**
 * 底部弹窗里的滚动区（支持嵌套滚动）：高度按内容自适应，但不超过屏幕高度的指定比例。
 *
 * <p>与 {@link BoundedScrollView} 的差别在于继承了 {@link NestedScrollView}：
 * {@code BottomSheetBehavior} 只会在内容中找到<b>嵌套滚动子视图</b>时才把手势交给内容，
 * 否则整块区域都被弹窗拽动，表现为「只能往一个方向滑」。带长内容的弹窗必须用本类。
 */
public class BoundedNestedScrollView extends NestedScrollView {

    /** 默认最多占屏幕高度的 62%。 */
    private static final float DEFAULT_MAX_RATIO = 0.62f;

    private final float maxRatio;

    public BoundedNestedScrollView(@NonNull Context context) {
        this(context, null);
    }

    public BoundedNestedScrollView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        TypedArray typed = context.obtainStyledAttributes(attrs, R.styleable.BoundedScrollView);
        maxRatio = typed.getFloat(R.styleable.BoundedScrollView_maxHeightRatio, DEFAULT_MAX_RATIO);
        typed.recycle();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
            int maxAvailable = MeasureSpec.getSize(heightMeasureSpec);
            int usedBySiblings = measureLinearParentUsedHeight(widthMeasureSpec, maxAvailable);
            int remaining = Math.max(0, maxAvailable - usedBySiblings);
            int ratioCap = (int) (getResources().getDisplayMetrics().heightPixels * maxRatio);
            int cap = Math.min(remaining, ratioCap);
            heightMeasureSpec = MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private int measureLinearParentUsedHeight(int childWidthSpec, int maxAvailable) {
        if (!(getParent() instanceof android.widget.LinearLayout)) {
            return 0;
        }
        android.widget.LinearLayout parent = (android.widget.LinearLayout) getParent();
        if (parent.getOrientation() != android.widget.LinearLayout.VERTICAL) {
            return 0;
        }
        int used = parent.getPaddingTop() + parent.getPaddingBottom();
        if (getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams) {
            android.view.ViewGroup.MarginLayoutParams selfLp =
                    (android.view.ViewGroup.MarginLayoutParams) getLayoutParams();
            used += selfLp.topMargin + selfLp.bottomMargin;
        }
        int siblingHeightSpec = MeasureSpec.makeMeasureSpec(maxAvailable, MeasureSpec.AT_MOST);
        for (int i = 0; i < parent.getChildCount(); i++) {
            android.view.View child = parent.getChildAt(i);
            if (child == this || child.getVisibility() == GONE) {
                continue;
            }
            android.view.ViewGroup.LayoutParams rawLp = child.getLayoutParams();
            int hMargins = 0;
            if (rawLp instanceof android.view.ViewGroup.MarginLayoutParams) {
                android.view.ViewGroup.MarginLayoutParams lp =
                        (android.view.ViewGroup.MarginLayoutParams) rawLp;
                used += lp.topMargin + lp.bottomMargin;
                hMargins = lp.leftMargin + lp.rightMargin;
            }
            int cwSpec = android.view.ViewGroup.getChildMeasureSpec(childWidthSpec, hMargins, rawLp.width);
            int chSpec = android.view.ViewGroup.getChildMeasureSpec(siblingHeightSpec, 0, rawLp.height);
            child.measure(cwSpec, chSpec);
            used += child.getMeasuredHeight();
        }
        return used;
    }
}
