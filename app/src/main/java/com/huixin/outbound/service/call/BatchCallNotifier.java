package com.huixin.outbound.service.call;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.huixin.outbound.R;
import com.huixin.outbound.ui.main.MainActivity;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.NotificationChannels;

/**
 * 批量外呼服务通知栏构造与状态保持：避免重入 {@code onStartCommand} 时覆盖当前播报/冷却文案。
 */
final class BatchCallNotifier {

    static final int NOTIFICATION_ID = 0x5A02;
    private static final String TAG = "CallService";

    private BatchCallNotifier() {
    }

    static boolean startForeground(Service service, String title, String content,
                                   boolean paused, boolean includeMicrophone) {
        Notification notification = build(service, title, content, paused);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
                boolean hasMicPerm = ContextCompat.checkSelfPermission(
                        service, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
                if (includeMicrophone && hasMicPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                }
                service.startForeground(NOTIFICATION_ID, notification, type);
            } else {
                service.startForeground(NOTIFICATION_ID, notification);
            }
            return true;
        } catch (Exception error) {
            Logger.w(TAG, "startForeground restricted by platform", error);
            return false;
        }
    }

    static Notification build(Context context, String title, String content, boolean paused) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        Intent pauseSvc = new Intent(context, OutboundCallService.class)
                .setAction(OutboundCallService.ACTION_PAUSE);
        Intent resumeSvc = new Intent(context, OutboundCallService.class)
                .setAction(OutboundCallService.ACTION_RESUME);
        PendingIntent pauseIntent = servicePendingIntent(context, 1, pauseSvc, flags);
        PendingIntent resumeIntent = servicePendingIntent(context, 2, resumeSvc, flags);
        Intent openUi = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openIntent = PendingIntent.getActivity(context, 3, openUi, flags);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, NotificationChannels.CHANNEL_CALL)
                .setSmallIcon(R.drawable.ic_nav_dialer)
                .setContentTitle(title)
                .setContentText(content)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true);
        if (paused) {
            builder.addAction(R.drawable.ic_play, "继续", resumeIntent);
        } else {
            builder.addAction(R.drawable.ic_pause, "暂停", pauseIntent);
        }
        return builder.build();
    }

    static void update(Context context, String title, String content, boolean paused) {
        try {
            NotificationManager manager =
                    (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.notify(NOTIFICATION_ID, build(context, title, content, paused));
            }
        } catch (Exception error) {
            Logger.w(TAG, "update notification failed", error);
        }
    }

    private static PendingIntent servicePendingIntent(Context context, int code, Intent intent, int flags) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return PendingIntent.getForegroundService(context, code, intent, flags);
        }
        return PendingIntent.getService(context, code, intent, flags);
    }
}
