package com.huixin.outbound.ui.common;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import androidx.annotation.NonNull;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * 统一底部弹窗：内容自动追加手势导航条安全区，避免底部按钮在不同机型上被裁切或贴底。
 *
 * <p>Material 的弹窗容器（container / coordinator）自带 {@code fitsSystemWindows=true}，
 * 会把系统栏 inset 消费掉，内容视图收不到真实 inset；因此改在 decor 上读取真实 inset，
 * 再把底部安全区补到内容视图上。
 */
public class HuixinBottomSheetDialog extends BottomSheetDialog {

    public HuixinBottomSheetDialog(@NonNull Context context, int theme) {
        super(context, theme);
    }

    @Override
    public void setContentView(@NonNull View view) {
        super.setContentView(view);
        if (view instanceof ViewGroup) {
            ((ViewGroup) view).setClipToPadding(false);
        }
        if (getWindow() != null) {
            getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        View decor = getWindow() == null ? null : getWindow().getDecorView();
        if (decor == null) {
            return;
        }
        final int baseBottom = view.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(decor, (target, insets) -> {
            WindowInsetsCompat dispatched = ViewCompat.onApplyWindowInsets(target, insets);
            int imeBottom = insets.isVisible(WindowInsetsCompat.Type.ime())
                    ? insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    : 0;
            int navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
            int desiredBottom = Math.max(navBottom, imeBottom);
            int ancestorBottomPad = sumAncestorPaddingBottom(view, decor);
            int extraBottom = Math.max(0, desiredBottom - ancestorBottomPad);
            view.setPadding(view.getPaddingLeft(), view.getPaddingTop(),
                    view.getPaddingRight(), baseBottom + extraBottom);
            return dispatched;
        });
        ViewCompat.requestApplyInsets(decor);
        installSheetBodyFit(view);
    }

    private static int sumAncestorPaddingBottom(@NonNull View view, @NonNull View stopAt) {
        int sum = 0;
        ViewParent p = view.getParent();
        while (p instanceof View) {
            View pv = (View) p;
            sum += pv.getPaddingBottom();
            if (pv == stopAt) {
                break;
            }
            p = pv.getParent();
        }
        return sum;
    }

    private static void installSheetBodyFit(@NonNull View rootView) {
        if (!(rootView instanceof android.widget.LinearLayout)) {
            return;
        }
        android.widget.LinearLayout container = (android.widget.LinearLayout) rootView;
        if (container.getOrientation() != android.widget.LinearLayout.VERTICAL) {
            return;
        }
        View flexChild = findFlexBodyChild(container);
        if (flexChild == null) {
            return;
        }
        container.getViewTreeObserver().addOnPreDrawListener(
                () -> adjustFlexChildHeight(container, flexChild));
    }

    private static View findFlexBodyChild(@NonNull android.widget.LinearLayout container) {
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child.findViewById(com.huixin.outbound.R.id.pickerSheetList) != null
                    || child.findViewById(com.huixin.outbound.R.id.pickList) != null) {
                return child;
            }
        }
        return null;
    }

    private static boolean adjustFlexChildHeight(
            @NonNull android.widget.LinearLayout container,
            @NonNull View flexChild) {
        View sheet = container.getParent() instanceof View ? (View) container.getParent() : null;
        View coordinator = sheet != null && sheet.getParent() instanceof View
                ? (View) sheet.getParent()
                : null;
        if (coordinator == null || coordinator.getHeight() <= 0 || container.getHeight() <= 0) {
            return true;
        }
        int availableHeight = coordinator.getHeight()
                - container.getPaddingTop()
                - container.getPaddingBottom();
        int fixedHeight = 0;
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child.getVisibility() == View.GONE) {
                continue;
            }
            android.view.ViewGroup.MarginLayoutParams lp =
                    (android.view.ViewGroup.MarginLayoutParams) child.getLayoutParams();
            int margins = lp.topMargin + lp.bottomMargin;
            fixedHeight += margins;
            if (child != flexChild) {
                int h = child.getHeight() > 0 ? child.getHeight() : child.getMeasuredHeight();
                fixedHeight += h;
            }
        }
        int maxFlex = Math.max(0, availableHeight - fixedHeight);
        android.view.ViewGroup.LayoutParams flexLp = flexChild.getLayoutParams();
        Object savedTag = flexChild.getTag(com.huixin.outbound.R.id.pickerSheetList);
        int flexHeight = flexChild.getHeight();
        int totalHeight = fixedHeight + flexHeight;
        if (totalHeight > availableHeight && flexHeight > maxFlex + 2) {
            if (!(savedTag instanceof Integer)) {
                flexChild.setTag(com.huixin.outbound.R.id.pickerSheetList, flexLp.height);
            }
            flexLp.height = maxFlex;
            flexChild.setLayoutParams(flexLp);
            return false;
        }
        if (savedTag instanceof Integer && maxFlex > flexHeight + 4) {
            int origHeight = (Integer) savedTag;
            int target = origHeight > 0 ? Math.min(origHeight, maxFlex) : origHeight;
            if (target == origHeight) {
                flexChild.setTag(com.huixin.outbound.R.id.pickerSheetList, null);
            }
            if (Math.abs(flexLp.height - target) > 2) {
                flexLp.height = target;
                flexChild.setLayoutParams(flexLp);
                return false;
            }
        }
        return true;
    }

    /**
     * 打开时直接展开到内容高度，并禁止折叠到 peek 高度。
     *
     * <p>用于带底部主按钮的弹窗：折叠态下底部按钮会被裁切，必须让用户先拖一下才能看到。
     */
    public void expandOnShow() {
        setOnShowListener(dialog -> {
            View sheet = findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet == null) {
                return;
            }
            BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        });
    }
}
