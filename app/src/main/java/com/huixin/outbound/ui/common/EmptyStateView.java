package com.huixin.outbound.ui.common;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.huixin.outbound.R;

/**
 * 空态提示：图标 + 主文案 + 副文案 + 可选行动按钮。
 */
public class EmptyStateView extends LinearLayout {

    private ImageView icon;
    private TextView title;
    private TextView subtitle;
    private TextView action;

    public EmptyStateView(Context context) {
        this(context, null);
    }

    public EmptyStateView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public EmptyStateView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(VERTICAL);
        setGravity(android.view.Gravity.CENTER);
        LayoutInflater.from(context).inflate(R.layout.view_empty_state, this, true);
        icon = findViewById(R.id.emptyIcon);
        title = findViewById(R.id.emptyTitle);
        subtitle = findViewById(R.id.emptySubtitle);
        action = findViewById(R.id.emptyAction);
    }

    public void bind(int iconRes, String titleText, String subtitleText) {
        bind(iconRes, titleText, subtitleText, null, null);
    }

    public void bind(int iconRes, String titleText, String subtitleText, String actionText, OnClickListener actionListener) {
        if (iconRes != 0) {
            icon.setImageResource(iconRes);
            icon.setVisibility(View.VISIBLE);
        } else {
            icon.setVisibility(View.GONE);
        }
        title.setText(titleText == null ? "" : titleText);
        if (subtitleText == null || subtitleText.trim().isEmpty()) {
            subtitle.setVisibility(View.GONE);
        } else {
            subtitle.setVisibility(View.VISIBLE);
            subtitle.setText(subtitleText);
        }
        if (actionText == null || actionText.trim().isEmpty() || actionListener == null) {
            action.setVisibility(View.GONE);
            action.setOnClickListener(null);
        } else {
            action.setVisibility(View.VISIBLE);
            action.setText(actionText);
            action.setOnClickListener(actionListener);
        }
    }
}
