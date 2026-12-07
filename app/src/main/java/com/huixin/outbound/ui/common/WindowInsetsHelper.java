package com.huixin.outbound.ui.common;

import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * 底部安全区工具：给贴底的内容（弹窗内容、固定底栏、列表尾部）追加系统手势导航条高度。
 *
 * <p>Android 15 强制边到边后，底部弹窗与全屏表单的最后一个按钮会被手势条裁切，
 * 不同机型的导航条高度还不一致（手势条 / 虚拟三键），必须按实际 inset 动态留白。
 */
public final class WindowInsetsHelper {

    private WindowInsetsHelper() {
    }

    /** 追加底部安全区（手势导航条高度）到目标视图的 paddingBottom。 */
    public static void applyBottomInset(@NonNull View view) {
        final int baseBottom = view.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(view, (target, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            int extraBottom = insets.isVisible(WindowInsetsCompat.Type.ime()) ? 0 : bars.bottom;
            target.setPadding(target.getPaddingLeft(), target.getPaddingTop(),
                    target.getPaddingRight(), baseBottom + extraBottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(view);
    }

    /** 追加底部安全区到滚动容器的内边距，并关闭 clipToPadding 让尾部内容可滚出安全区。 */
    public static void applyScrollBottomInset(@NonNull ViewGroup scrollContainer) {
        scrollContainer.setClipToPadding(false);
        applyBottomInset(scrollContainer);
    }
}
