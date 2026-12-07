package com.huixin.outbound.ui.tasks;

import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;

import java.util.ArrayList;
import java.util.List;

/**
 * 任务名单落库：编辑态先把已取消勾选的客户移出队列，再追加新增客户，最后重算任务计数器。
 */
final class TaskQueueSync {

    /** 名单同步完成回调。 */
    interface OnSyncedListener {
        void onSynced();

        void onFailed(Throwable error);
    }

    private final TaskRepository repository;
    private final long taskId;
    private final List<Long> customerIds;
    private final boolean prune;
    private final OnSyncedListener listener;

    private TaskQueueSync(TaskRepository repository, long taskId, List<Long> customerIds,
                          boolean prune, OnSyncedListener listener) {
        this.repository = repository;
        this.taskId = taskId;
        this.customerIds = customerIds;
        this.prune = prune;
        this.listener = listener;
    }

    /**
     * @param prune 是否需要把不在 {@code customerIds} 中的队列项移出（编辑既有任务时为 true）
     */
    static void sync(TaskRepository repository, long taskId, List<Long> customerIds, boolean prune,
                     OnSyncedListener listener) {
        new TaskQueueSync(repository, taskId, customerIds, prune, listener).start();
    }

    private void start() {
        if (!prune) {
            enqueue();
            return;
        }
        repository.loadQueue(taskId, new RepositoryCallback<List<TaskQueueItemEntity>>() {
            @Override
            public void onSuccess(List<TaskQueueItemEntity> result) {
                List<Long> removed = new ArrayList<>();
                if (result != null) {
                    java.util.Set<Long> targetIds = new java.util.HashSet<>(customerIds);
                    for (TaskQueueItemEntity item : result) {
                        if (!targetIds.contains(item.customerId)) {
                            removed.add(item.id);
                        }
                    }
                }
                if (removed.isEmpty()) {
                    enqueue();
                    return;
                }
                repository.removeQueueItems(taskId, removed, new RepositoryCallback<Boolean>() {
                    @Override
                    public void onSuccess(Boolean ok) {
                        enqueue();
                    }

                    @Override
                    public void onError(Throwable error) {
                        listener.onFailed(error);
                    }
                });
            }

            @Override
            public void onError(Throwable error) {
                listener.onFailed(error);
            }
        });
    }

    private void enqueue() {
        if (customerIds.isEmpty()) {
            refreshCounters();
            return;
        }
        repository.enqueueCustomers(taskId, customerIds, new RepositoryCallback<Integer>() {
            @Override
            public void onSuccess(Integer added) {
                refreshCounters();
            }

            @Override
            public void onError(Throwable error) {
                listener.onFailed(error);
            }
        });
    }

    /** 重算 4 个计数器，避免名单变更后「已呼数」大于「总数」。 */
    private void refreshCounters() {
        repository.refreshCounters(taskId, new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                listener.onSynced();
            }

            @Override
            public void onError(Throwable error) {
                listener.onSynced();
            }
        });
    }
}
