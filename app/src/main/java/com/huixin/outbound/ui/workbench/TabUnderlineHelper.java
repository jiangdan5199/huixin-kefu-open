package com.huixin.outbound.ui.workbench;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.huixin.outbound.R;

/**
 * 统一绘制带底部品牌色指示线的水平分段标签。
 */
final class TabUnderlineHelper {

    private TabUnderlineHelper() {
    }

    static TextView addTab(Context context, LinearLayout container, String label, boolean active,
                           View.OnClickListener onClick) {
        int brand = context.getColor(R.color.brand_primary);
        int secondary = context.getColor(R.color.ink_secondary);
        TextView tab = new TextView(context);
        tab.setText(label);
        tab.setGravity(Gravity.CENTER);
        tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tab.setTextColor(active ? brand : secondary);
        tab.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        tab.setPadding(dp(context, 2), 0, dp(context, 2), 0);

        GradientDrawable line = new GradientDrawable();
        line.setColor(active ? brand : Color.TRANSPARENT);
        line.setSize(0, dp(context, 2));
        LayerDrawable layer = new LayerDrawable(new Drawable[]{line});
        layer.setLayerInset(0, 0, dp(context, 30), 0, 0);
        tab.setBackground(layer);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        params.setMarginEnd(dp(context, 16));
        tab.setLayoutParams(params);
        tab.setOnClickListener(onClick);
        container.addView(tab);
        return tab;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
