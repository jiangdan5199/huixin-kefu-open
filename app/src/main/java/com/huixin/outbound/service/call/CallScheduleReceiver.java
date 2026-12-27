package com.huixin.outbound.service.call;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.text.TextUtils;

import androidx.core.app.NotificationCompat;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.ui.main.MainActivity;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.NotificationChannels;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

/**
 * 定时唤醒接收器：处理外呼时段唤醒与预约回拨到点通知提醒。
 */
public class CallScheduleReceiver extends BroadcastReceiver {

    private static final String TAG = "CallScheduleRx";
    private static final int CALLBACK_NOTIFY_BASE = 0x6300;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        if (CallScheduleManager.ACTION_WAKE_TASKS.equals(action)) {
            PendingResult pending = goAsync();
            Context app = context.getApplicationContext();
            AppExecutors.io().execute(() -> {
                try {
                    if (!AppDatabase.get(app).taskDao().loadRunning().isEmpty()) {
                        OutboundCallService.refresh(app);
                    }
                } catch (Throwable error) {
                    Logger.w(TAG, "wake tasks failed", error);
                } finally {
                    pending.finish();
                }
            });
            return;
        }
        if (CallScheduleManager.ACTION_CALLBACK_DUE.equals(action)) {
            long reminderId = intent.getLongExtra(CallScheduleManager.EXTRA_REMINDER_ID, 0L);
            PendingResult pending = goAsync();
            Context app = context.getApplicationContext();
            AppExecutors.io().execute(() -> {
                try {
                    long now = System.currentTimeMillis();
                    boolean triggeredTarget = false;
                    java.util.List<CallbackReminderEntity> dueList =
                            AppDatabase.get(app).callbackDao().loadPending();
                    if (dueList != null) {
                        for (CallbackReminderEntity item : dueList) {
                            if (item == null || item.isDone) {
                                continue;
                            }
                            if (item.id != reminderId && item.remindAt > now) {
                                continue;
                            }
                            if (item.id == reminderId) {
                                triggeredTarget = true;
                            }
                            if (CallScheduleManager.getNotifiedRemindAt(app, item.id) != item.remindAt) {
                                CallScheduleManager.markCallbackNotified(app, item.id, item.remindAt);
                                postCallbackNotification(app, item);
                            }
                        }
                    }
                    if (!triggeredTarget && reminderId > 0) {
                        CallbackReminderEntity entity = AppDatabase.get(app).callbackDao().loadById(reminderId);
                        if (entity != null && !entity.isDone) {
                            if (CallScheduleManager.getNotifiedRemindAt(app, entity.id) != entity.remindAt) {
                                CallScheduleManager.markCallbackNotified(app, entity.id, entity.remindAt);
                                postCallbackNotification(app, entity);
                            }
                        } else {
                            CallScheduleManager.clearCallbackNotified(app, reminderId);
                        }
                    }
                } catch (Throwable error) {
                    Logger.w(TAG, "notify callback reminder failed", error);
                } finally {
                    CallScheduleManager.rescheduleNextCallback(app);
                    pending.finish();
                }
            });
        }
    }

    private static void postCallbackNotification(Context context, CallbackReminderEntity reminder) {
        NotificationChannels.ensure(context);
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        Intent launch = new Intent(context, MainActivity.class)
                .putExtra(CallScheduleManager.EXTRA_OPEN_CALLBACKS, true)
                .putExtra(CallScheduleManager.EXTRA_REMINDER_ID, reminder.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent contentIntent = PendingIntent.getActivity(context, (int) reminder.id, launch, flags);
        String who = TextUtils.isEmpty(reminder.customerName)
                ? PhoneUtil.mask(reminder.phone)
                : reminder.customerName;
        String detail = TextUtils.isEmpty(reminder.reason)
                ? "已到预约时间（" + TimeUtil.formatRelative(reminder.remindAt) + "），点击前往回拨"
                : reminder.reason + "，点击前往回拨";
        Notification notification = new NotificationCompat.Builder(context, NotificationChannels.CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_bell)
                .setContentTitle("预约回拨提醒 · " + who)
                .setContentText(detail)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(detail))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build();
        manager.notify(CALLBACK_NOTIFY_BASE + (int) (reminder.id % 1000), notification);
    }
}
