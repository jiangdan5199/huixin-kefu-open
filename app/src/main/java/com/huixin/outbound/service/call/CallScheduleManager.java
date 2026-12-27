package com.huixin.outbound.service.call;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

import java.util.List;

/**
 * 定时调度管理器：
 * 1) 拨打时段外 / 待重呼任务睡眠期间注册系统唤醒闹钟，防止 Doze 息屏错过窗口；
 * 2) 为未完成的预约回拨提醒注册到点告警，到点通过 {@code NotificationChannels.CHANNEL_ALERT} 推送提醒。
 */
public final class CallScheduleManager {

    private static final String TAG = "CallSchedule";
    private static final int REQ_TASK_WAKE = 0x6201;
    private static final int REQ_CALLBACK_ALARM = 0x6202;
    private static final String NOTIFIED_PREFS = "hx_callback_notified";
    private static final String KEY_PREFIX = "rem_";

    static final String ACTION_WAKE_TASKS = "com.huixin.outbound.action.WAKE_TASKS";
    static final String ACTION_CALLBACK_DUE = "com.huixin.outbound.action.CALLBACK_DUE";
    static final String EXTRA_REMINDER_ID = "reminder_id";
    public static final String EXTRA_OPEN_CALLBACKS = "open_callbacks";

    interface NotifiedLookup {
        long getNotifiedRemindAt(long reminderId);
    }

    private CallScheduleManager() {
    }

    /** 预约在指定时间戳唤醒批量外呼调度器。 */
    public static void scheduleTaskWake(Context context, long triggerAtMs) {
        if (context == null || triggerAtMs <= System.currentTimeMillis()) {
            return;
        }
        Context app = context.getApplicationContext();
        AlarmManager manager = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) {
            return;
        }
        Intent intent = new Intent(app, CallScheduleReceiver.class).setAction(ACTION_WAKE_TASKS);
        PendingIntent pi = pendingBroadcast(app, REQ_TASK_WAKE, intent);
        setIdleAwareAlarm(manager, triggerAtMs, pi);
        Logger.i(TAG, "scheduled task wake at " + triggerAtMs);
    }

    public static void cancelTaskWake(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        AlarmManager manager = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) {
            return;
        }
        Intent intent = new Intent(app, CallScheduleReceiver.class).setAction(ACTION_WAKE_TASKS);
        manager.cancel(pendingBroadcast(app, REQ_TASK_WAKE, intent));
    }

    /** 记录某条预约回拨已按当前 remindAt 弹出通知，避免逾期记录每 2~5 秒无限重设闹钟刷屏。 */
    public static void markCallbackNotified(Context context, long reminderId, long remindAtMs) {
        if (context == null || reminderId <= 0L) {
            return;
        }
        context.getApplicationContext()
                .getSharedPreferences(NOTIFIED_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_PREFIX + reminderId, remindAtMs)
                .apply();
    }

    /** 清理已完成或删除的预约提醒已通知标记。 */
    public static void clearCallbackNotified(Context context, long reminderId) {
        if (context == null || reminderId <= 0L) {
            return;
        }
        context.getApplicationContext()
                .getSharedPreferences(NOTIFIED_PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PREFIX + reminderId)
                .apply();
    }

    static long getNotifiedRemindAt(Context context, long reminderId) {
        if (context == null || reminderId <= 0L) {
            return Long.MIN_VALUE;
        }
        return context.getApplicationContext()
                .getSharedPreferences(NOTIFIED_PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_PREFIX + reminderId, Long.MIN_VALUE);
    }

    static CallbackReminderEntity selectNextUnnotifiedReminder(
            List<CallbackReminderEntity> pending, NotifiedLookup lookup) {
        if (pending == null || pending.isEmpty()) {
            return null;
        }
        for (CallbackReminderEntity item : pending) {
            if (item == null || item.isDone) {
                continue;
            }
            long notifiedForAt = lookup == null ? Long.MIN_VALUE : lookup.getNotifiedRemindAt(item.id);
            if (notifiedForAt == item.remindAt) {
                continue;
            }
            return item;
        }
        return null;
    }

    /** 根据数据库中最近一条尚未通知过的未完成预约回拨重新设置/取消系统闹钟。 */
    public static void rescheduleNextCallback(Context context) {
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        AppExecutors.io().execute(() -> {
            try {
                List<CallbackReminderEntity> pending = AppDatabase.get(app).callbackDao().loadPending();
                AlarmManager manager = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
                if (manager == null) {
                    return;
                }
                android.content.SharedPreferences notifiedPrefs =
                        app.getSharedPreferences(NOTIFIED_PREFS, Context.MODE_PRIVATE);
                CallbackReminderEntity nearest = selectNextUnnotifiedReminder(
                        pending, id -> notifiedPrefs.getLong(KEY_PREFIX + id, Long.MIN_VALUE));
                if (nearest == null) {
                    Intent cancelIntent = new Intent(app, CallScheduleReceiver.class).setAction(ACTION_CALLBACK_DUE);
                    manager.cancel(pendingBroadcast(app, REQ_CALLBACK_ALARM, cancelIntent));
                    return;
                }
                long now = System.currentTimeMillis();
                long triggerAt = Math.max(now + 2000L, nearest.remindAt);
                Intent intent = new Intent(app, CallScheduleReceiver.class)
                        .setAction(ACTION_CALLBACK_DUE)
                        .putExtra(EXTRA_REMINDER_ID, nearest.id);
                setIdleAwareAlarm(manager, triggerAt, pendingBroadcast(app, REQ_CALLBACK_ALARM, intent));
                Logger.i(TAG, "scheduled callback reminder id=" + nearest.id + " at=" + triggerAt);
            } catch (Throwable error) {
                Logger.w(TAG, "reschedule callback reminder failed", error);
            }
        });
    }

    private static PendingIntent pendingBroadcast(Context context, int requestCode, Intent intent) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(context, requestCode, intent, flags);
    }

    private static void setIdleAwareAlarm(AlarmManager manager, long triggerAtMs, PendingIntent pi) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !manager.canScheduleExactAlarms()) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            } else {
                manager.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            }
        } catch (SecurityException error) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            } else {
                manager.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            }
        }
    }
}
