package com.huixin.outbound.data.repository;

import android.content.Context;

import androidx.lifecycle.LiveData;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.dao.CallbackDao;
import com.huixin.outbound.data.db.entity.CallbackReminderEntity;
import com.huixin.outbound.service.call.CallScheduleManager;

import java.util.List;

/**
 * 预约回拨提醒仓储。
 */
public final class CallbackRepository {

    private static volatile CallbackRepository instance;

    private final Context appContext;
    private final CallbackDao callbackDao;

    private CallbackRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.callbackDao = AppDatabase.get(this.appContext).callbackDao();
    }

    public static CallbackRepository get(Context context) {
        if (instance == null) {
            synchronized (CallbackRepository.class) {
                if (instance == null) {
                    instance = new CallbackRepository(context);
                }
            }
        }
        return instance;
    }

    public LiveData<List<CallbackReminderEntity>> observePending() {
        return callbackDao.observePending();
    }

    public LiveData<Integer> observePendingCount() {
        return callbackDao.observePendingCount();
    }

    public void insert(CallbackReminderEntity reminder, RepositoryCallback<Long> cb) {
        Repositories.exec(() -> {
            if (reminder == null) {
                throw new IllegalArgumentException("回拨提醒不能为空");
            }
            List<CallbackReminderEntity> existing = callbackDao.loadPending();
            if (existing != null) {
                for (CallbackReminderEntity item : existing) {
                    if (item == null) {
                        continue;
                    }
                    boolean sameCustomer = reminder.customerId > 0 && item.customerId == reminder.customerId;
                    boolean samePhone = reminder.phone != null && !reminder.phone.isEmpty()
                            && reminder.phone.equals(item.phone);
                    if ((sameCustomer || samePhone) && Math.abs(item.remindAt - reminder.remindAt) <= 10 * 60_000L) {
                        return item.id;
                    }
                }
            }
            long id = callbackDao.insert(reminder);
            CallScheduleManager.clearCallbackNotified(appContext, id);
            CallScheduleManager.rescheduleNextCallback(appContext);
            return id;
        }, cb);
    }

    public void markDone(long id, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            callbackDao.markDone(id);
            CallScheduleManager.clearCallbackNotified(appContext, id);
            CallScheduleManager.rescheduleNextCallback(appContext);
        }, cb);
    }

    public void delete(CallbackReminderEntity reminder, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (reminder == null) {
                throw new IllegalArgumentException("回拨提醒不能为空");
            }
            callbackDao.delete(reminder);
            CallScheduleManager.clearCallbackNotified(appContext, reminder.id);
            CallScheduleManager.rescheduleNextCallback(appContext);
        }, cb);
    }
}
