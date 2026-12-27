package com.huixin.outbound.data.repository;

import android.content.Context;
import android.database.Cursor;

import androidx.lifecycle.LiveData;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.dao.CallDao;
import com.huixin.outbound.data.db.dao.CustomerDao;
import com.huixin.outbound.data.db.dao.TaskDao;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 外呼任务聚合仓储：任务主表 + 拨打队列 + 计数刷新。
 */
public final class TaskRepository {

    private static final String TAG = "TaskRepo";
    private static final String GRADE_HIGH = "A";

    private static volatile TaskRepository instance;

    private final Context appContext;
    private final AppDatabase db;
    private final TaskDao taskDao;
    private final CustomerDao customerDao;
    private final CallDao callDao;

    private TaskRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.db = AppDatabase.get(this.appContext);
        this.taskDao = db.taskDao();
        this.customerDao = db.customerDao();
        this.callDao = db.callDao();
    }

    public static TaskRepository get(Context context) {
        if (instance == null) {
            synchronized (TaskRepository.class) {
                if (instance == null) {
                    instance = new TaskRepository(context);
                }
            }
        }
        return instance;
    }

    public LiveData<List<OutboundTaskEntity>> observeAll() {
        return taskDao.observeAll();
    }

    public void loadAll(RepositoryCallback<List<OutboundTaskEntity>> cb) {
        Repositories.exec(taskDao::loadAll, cb);
    }

    public void loadById(long id, RepositoryCallback<OutboundTaskEntity> cb) {
        Repositories.exec(() -> taskDao.loadById(id), cb);
    }

    public void save(OutboundTaskEntity task, RepositoryCallback<Long> cb) {
        Repositories.exec(() -> {
            if (task == null) {
                throw new IllegalArgumentException("外呼任务不能为空");
            }
            long now = TimeUtil.now();
            if (task.id <= 0) {
                task.id = 0;
                task.createdAt = now;
                return taskDao.insert(task);
            }
            if (task.createdAt <= 0) {
                task.createdAt = now;
            }
            taskDao.update(task);
            return task.id;
        }, cb);
    }

    public void delete(long id, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            taskDao.deleteById(id);
            com.huixin.outbound.service.call.OutboundCallService.refresh(appContext);
        }, cb);
    }

    public void setStatus(long taskId, String status, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            OutboundTaskEntity task = taskDao.loadById(taskId);
            if (task == null) {
                throw new IllegalStateException("外呼任务不存在: " + taskId);
            }
            task.status = status == null ? OutboundTaskEntity.STATUS_PAUSED : status;
            taskDao.update(task);
        }, cb);
    }

    public LiveData<List<TaskQueueItemEntity>> observeQueue(long taskId) {
        return taskDao.observeQueue(taskId);
    }

    public void loadQueue(long taskId, RepositoryCallback<List<TaskQueueItemEntity>> cb) {
        Repositories.exec(() -> taskDao.loadQueue(taskId), cb);
    }

    /**
     * 追加待拨打队列项：已在队列中的客户自动跳过，返回本次新增条数，并同步任务 totalCount。
     */
    public void enqueueCustomers(long taskId, List<Long> customerIds, RepositoryCallback<Integer> cb) {
        Repositories.exec(() -> {
            if (customerIds == null || customerIds.isEmpty()) {
                return 0;
            }
            final int[] added = new int[1];
            db.runInTransaction(() -> {
                Set<Long> queued = new HashSet<>();
                for (TaskQueueItemEntity item : taskDao.loadQueue(taskId)) {
                    queued.add(item.customerId);
                }
                Integer max = taskDao.maxSortOrder(taskId);
                int sortOrder = max == null ? 0 : max + 1;
                List<TaskQueueItemEntity> batch = new ArrayList<>();
                for (Long customerId : customerIds) {
                    if (customerId == null || customerId <= 0 || !queued.add(customerId)) {
                        continue;
                    }
                    CustomerEntity customer = customerDao.loadById(customerId);
                    if (com.huixin.outbound.service.call.CustomerDncPolicy.isBlocked(customer)) {
                        continue;
                    }
                    TaskQueueItemEntity item = new TaskQueueItemEntity();
                    item.id = 0;
                    item.taskId = taskId;
                    item.customerId = customerId;
                    item.callStatus = TaskQueueItemEntity.STATUS_PENDING;
                    item.retryCount = 0;
                    item.nextRetryAt = 0;
                    item.sortOrder = sortOrder++;
                    batch.add(item);
                }
                if (!batch.isEmpty()) {
                    taskDao.insertQueueItems(batch);
                    added[0] = batch.size();
                }
                OutboundTaskEntity task = taskDao.loadById(taskId);
                if (task != null) {
                    task.totalCount = taskDao.countQueue(taskId);
                    if (!batch.isEmpty() && OutboundTaskEntity.STATUS_DONE.equals(task.status)) {
                        task.status = OutboundTaskEntity.STATUS_PAUSED;
                    }
                    taskDao.update(task);
                }
            });
            return added[0];
        }, cb);
    }

    /**
     * 移出单条队列项，并重算所属任务的全部计数器。
     */
    public void removeQueueItem(long itemId, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> db.runInTransaction(() -> {
            long taskId = findTaskIdOfQueueItem(itemId);
            taskDao.deleteQueueItem(itemId);
            if (taskId > 0) {
                recomputeTaskCountersSync(taskId);
            }
        }), cb);
    }

    /** 批量移出队列项（单事务提交）并重算所属任务计数。 */
    public void removeQueueItems(long taskId, List<Long> itemIds, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> db.runInTransaction(() -> {
            if (itemIds != null) {
                for (Long itemId : itemIds) {
                    if (itemId != null && itemId > 0) {
                        taskDao.deleteQueueItem(itemId);
                    }
                }
            }
            if (taskId > 0) {
                recomputeTaskCountersSync(taskId);
            }
        }), cb);
    }

    public void loadNextPending(long taskId, long nowMs, RepositoryCallback<TaskQueueItemEntity> cb) {
        Repositories.exec(() -> taskDao.loadNextPending(taskId, nowMs), cb);
    }

    public TaskQueueItemEntity loadNextPendingSync(long taskId, long nowMs) {
        return taskDao.loadNextPending(taskId, nowMs);
    }

    public void loadEarliestNextRetryAt(long taskId, long nowMs, RepositoryCallback<Long> cb) {
        Repositories.exec(() -> taskDao.loadEarliestNextRetryAt(taskId, nowMs), cb);
    }

    public void resetStuckDialingItems(RepositoryCallback<Boolean> cb) {
        Repositories.run(taskDao::resetStuckDialingItems, cb);
    }

    public void pauseAllRunning(RepositoryCallback<Boolean> cb) {
        Repositories.run(taskDao::pauseAllRunning, cb);
    }

    public void updateQueueItem(TaskQueueItemEntity item, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            if (item == null) {
                throw new IllegalArgumentException("队列项不能为空");
            }
            taskDao.updateQueueItem(item);
        }, cb);
    }

    /**
     * 依据队列状态与通话明细重算任务的 4 个计数器并落库（事务化且按 SQLite 500 参数分批查询）。
     */
    public void refreshCounters(long taskId, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> db.runInTransaction(() -> {
            if (taskDao.loadById(taskId) == null) {
                throw new IllegalStateException("外呼任务不存在: " + taskId);
            }
            recomputeTaskCountersSync(taskId);
        }), cb);
    }

    /** 刷新所有运行中及最近结束任务的统计（用于挂断后异步意向分析入库同步高意向数）。 */
    public void refreshRunningCounters() {
        AppExecutors.io().execute(() -> {
            try {
                db.runInTransaction(() -> {
                    List<OutboundTaskEntity> all = taskDao.loadAll();
                    if (all == null) {
                        return;
                    }
                    int recentNonRunning = 0;
                    for (OutboundTaskEntity task : all) {
                        if (task == null) {
                            continue;
                        }
                        if (OutboundTaskEntity.STATUS_RUNNING.equals(task.status)) {
                            recomputeTaskCountersSync(task.id);
                        } else if (recentNonRunning < 5) {
                            recomputeTaskCountersSync(task.id);
                            recentNonRunning++;
                        }
                    }
                });
            } catch (Throwable error) {
                Logger.w(TAG, "refresh running counters failed", error);
            }
        });
    }

    void recomputeTaskCountersSync(long taskId) {
        OutboundTaskEntity task = taskDao.loadById(taskId);
        if (task == null) {
            return;
        }
        List<TaskQueueItemEntity> queue = taskDao.loadQueue(taskId);
        List<Long> customerIds = new ArrayList<>();
        for (TaskQueueItemEntity item : queue) {
            customerIds.add(item.customerId);
        }
        Map<Long, String> phoneByCustomer = new HashMap<>();
        if (!customerIds.isEmpty()) {
            List<CustomerEntity> customers = Repositories.collectChunks(customerIds, customerDao::loadByIds);
            for (CustomerEntity customer : customers) {
                phoneByCustomer.put(customer.id, customer.phone);
            }
        }
        int called = 0;
        int connected = 0;
        int highIntent = 0;
        for (TaskQueueItemEntity item : queue) {
            // 队列中仍为 PENDING 且未重呼过的号码说明在本任务内尚未拨出，不得被其他历史任务污染计数；
            // 已进入重呼冷却期（PENDING 但 retryCount > 0）的号码应计入已呼。
            boolean attempted = !TaskQueueItemEntity.STATUS_PENDING.equals(item.callStatus)
                    || item.retryCount > 0;
            boolean itemConnected = TaskQueueItemEntity.STATUS_CONNECTED.equals(item.callStatus);
            boolean itemHighIntent = false;
            if (itemConnected) {
                String phone = phoneByCustomer.get(item.customerId);
                String normalized = phone == null ? "" : PhoneUtil.normalize(phone);
                if (!normalized.isEmpty()) {
                    CallRecordEntity record = callDao.loadRecordByPhone(normalized);
                    if (record != null && GRADE_HIGH.equals(record.latestIntent)) {
                        itemHighIntent = true;
                    }
                }
            }
            if (attempted) {
                called++;
            }
            if (itemConnected) {
                connected++;
            }
            if (itemHighIntent) {
                highIntent++;
            }
        }
        task.totalCount = queue.size();
        task.calledCount = called;
        task.connectedCount = connected;
        task.highIntentCount = highIntent;
        taskDao.update(task);
    }

    public void countPending(long taskId, RepositoryCallback<Integer> cb) {
        Repositories.exec(() -> taskDao.countPending(taskId), cb);
    }

    private long findTaskIdOfQueueItem(long itemId) {
        Cursor cursor = null;
        try {
            cursor = db.query("SELECT taskId FROM task_queue_items WHERE id = ? LIMIT 1",
                    new Object[]{itemId});
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getLong(0);
            }
        } catch (Throwable error) {
            Logger.w(TAG, "查询队列项所属任务失败", error);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return 0;
    }
}
