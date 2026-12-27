package com.huixin.outbound.util;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;

/**
 * 通知渠道：通话前台服务、任务进度、预警提醒。
 */
public final class NotificationChannels {

    public static final String CHANNEL_CALL = "hx_call";
    public static final String CHANNEL_TASK = "hx_task";
    public static final String CHANNEL_ALERT = "hx_alert";

    private NotificationChannels() {
    }

    public static void ensure(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        manager.createNotificationChannel(build(CHANNEL_CALL, "实时通话", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(build(CHANNEL_TASK, "外呼任务进度", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(build(CHANNEL_ALERT, "敏感词与异常预警", NotificationManager.IMPORTANCE_HIGH));
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private static NotificationChannel build(String id, String name, int importance) {
        NotificationChannel channel = new NotificationChannel(id, name, importance);
        channel.setShowBadge(false);
        channel.enableVibration(false);
        return channel;
    }
}
