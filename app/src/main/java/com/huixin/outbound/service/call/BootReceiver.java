package com.huixin.outbound.service.call;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.core.os.UserManagerCompat;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.hardware.hfp.UsbBtDongleManager;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;

/**
 * 开机自启：仅在用户解锁后按实际存在「运行中任务」与「未完成预约回拨」按需恢复调度与提醒闹钟，
 * 避免无任务时无端开机拉起前台服务触发 Android 14/15 后台限制。
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        if (!UserManagerCompat.isUserUnlocked(context)) {
            Logger.w(TAG, "user locked on boot, skip service start");
            return;
        }
        final Context app = context.getApplicationContext();
        final PendingResult pending = goAsync();
        AppExecutors.io().execute(() -> {
            try {
                UsbBtDongleManager dongle = UsbBtDongleManager.getInstance(app);
                dongle.refreshState();
                CallScheduleManager.rescheduleNextCallback(app);
                if (!AppDatabase.get(app).taskDao().loadRunning().isEmpty()) {
                    // 开机/覆盖安装后 USB/HFP 尚在握手，不立刻抢起 connectedDevice/microphone 前台服务以免触发后台限流或被 DialPreflight 误暂停；
                    // 优先安排一次短延时唤醒等待适配器就绪后自然恢复调度。
                    Logger.i(TAG, "boot/update with running tasks, schedule delayed task wake");
                    CallScheduleManager.scheduleTaskWake(app, System.currentTimeMillis() + 8000L);
                } else {
                    Logger.i(TAG, "boot completed: no running tasks, skip foreground service");
                }
            } catch (Exception error) {
                Logger.w(TAG, "boot receiver task restore skipped by OS policy", error);
            } finally {
                pending.finish();
            }
        });
    }
}
