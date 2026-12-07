package com.huixin.outbound.ui.tasks;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;

/**
 * 任务进度与状态展示：列表卡片与详情弹窗共用。
 */
final class TaskProgress {

    private TaskProgress() {
    }

    static int percentOf(OutboundTaskEntity task) {
        if (task == null || task.totalCount <= 0) {
            return 0;
        }
        int value = Math.round(task.calledCount * 100f / task.totalCount);
        return Math.max(0, Math.min(100, value));
    }

    /** 通过权重渲染进度条，避免测量宽度。 */
    static void bindProgress(View fill, View rest, int percent) {
        LinearLayout.LayoutParams fillParams = (LinearLayout.LayoutParams) fill.getLayoutParams();
        fillParams.weight = percent;
        fill.setLayoutParams(fillParams);
        LinearLayout.LayoutParams restParams = (LinearLayout.LayoutParams) rest.getLayoutParams();
        restParams.weight = 100 - percent;
        rest.setLayoutParams(restParams);
    }

    static String statusLabel(String status) {
        if (OutboundTaskEntity.STATUS_RUNNING.equals(status)) {
            return "进行中";
        }
        if (OutboundTaskEntity.STATUS_DONE.equals(status)) {
            return "已完成";
        }
        return "已暂停";
    }

    static void applyStatusChip(TextView view, String status) {
        Context context = view.getContext();
        int backgroundRes;
        int colorRes;
        if (OutboundTaskEntity.STATUS_RUNNING.equals(status)) {
            backgroundRes = R.drawable.bg_chip_green;
            colorRes = R.color.semantic_green;
        } else if (OutboundTaskEntity.STATUS_DONE.equals(status)) {
            backgroundRes = R.drawable.bg_chip_neutral;
            colorRes = R.color.ink_secondary;
        } else {
            backgroundRes = R.drawable.bg_chip_amber;
            colorRes = R.color.semantic_amber;
        }
        view.setText(statusLabel(status));
        view.setBackgroundResource(backgroundRes);
        view.setTextColor(context.getColor(colorRes));
    }

    /** 渲染「启动 / 暂停」切换按钮。 */
    static void applyToggle(TextView view, String status) {
        Context context = view.getContext();
        boolean running = OutboundTaskEntity.STATUS_RUNNING.equals(status);
        int colorRes = running ? R.color.semantic_amber : R.color.semantic_green;
        view.setText(running ? "暂停" : "启动");
        view.setBackgroundResource(running ? R.drawable.bg_chip_amber : R.drawable.bg_chip_green);
        view.setTextColor(context.getColor(colorRes));
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(
                running ? R.drawable.ic_pause : R.drawable.ic_play, 0, 0, 0);
        view.setCompoundDrawableTintList(ColorStateList.valueOf(context.getColor(colorRes)));
    }
}
