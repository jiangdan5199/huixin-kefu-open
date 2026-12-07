package com.huixin.outbound.ui.common;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.huixin.outbound.R;

/**
 * 通用二次确认弹窗（居中图标卡片 + 等宽胶囊双按钮）。
 */
public final class ConfirmDialog {

    public interface OnConfirmListener {
        void onConfirm();
    }

    private ConfirmDialog() {
    }

    public static void show(Context context, String title, String message, String confirmText,
                            boolean danger, OnConfirmListener listener) {
        if (context == null) {
            return;
        }
        View content = LayoutInflater.from(context).inflate(R.layout.dialog_confirm, null, false);
        View iconBg = content.findViewById(R.id.confirmIconBg);
        ImageView iconView = content.findViewById(R.id.confirmIcon);
        TextView titleView = content.findViewById(R.id.confirmTitle);
        TextView messageView = content.findViewById(R.id.confirmMessage);
        TextView cancelView = content.findViewById(R.id.confirmCancel);
        TextView confirmView = content.findViewById(R.id.confirmOk);

        titleView.setText(title == null ? "" : title);
        messageView.setText(message == null ? "" : message);
        confirmView.setText(confirmText == null ? context.getString(R.string.common_confirm) : confirmText);

        if (danger) {
            iconBg.setBackgroundResource(R.drawable.bg_chip_danger);
            iconView.setImageResource(R.drawable.ic_trash_2);
            iconView.setImageTintList(ColorStateList.valueOf(context.getColor(R.color.semantic_danger)));
            confirmView.setBackgroundResource(R.drawable.bg_btn_solid_danger_pill);
            confirmView.setTextColor(context.getColor(R.color.ink_on_brand));
        } else {
            iconBg.setBackgroundResource(R.drawable.bg_chip_brand);
            iconView.setImageResource(R.drawable.ic_alert_circle);
            iconView.setImageTintList(ColorStateList.valueOf(context.getColor(R.color.brand_primary)));
            confirmView.setBackgroundResource(R.drawable.bg_btn_primary_pill);
            confirmView.setTextColor(context.getColor(R.color.ink_on_brand));
        }

        AlertDialog dialog = new AlertDialog.Builder(context, R.style.Theme_HuixinOutbound_Dialog)
                .setView(content)
                .setCancelable(true)
                .create();
        cancelView.setOnClickListener(v -> dialog.dismiss());
        confirmView.setOnClickListener(v -> {
            dialog.dismiss();
            if (listener != null) {
                listener.onConfirm();
            }
        });
        dialog.show();
    }

    public static void showDanger(Context context, String title, String message, OnConfirmListener listener) {
        show(context, title, message, context.getString(R.string.common_delete), true, listener);
    }
}
