package com.huixin.outbound.ui.tasks;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.databinding.TaskSheetQueueBinding;
import com.huixin.outbound.util.FormatUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 任务拨打队列弹窗：列出队列客户、状态与重试次数，支持单条移出队列。
 */
public final class TaskQueueSheet {

    public interface OnQueueChangedListener {
        void onQueueChanged();
    }

    private final Context context;
    private final OutboundTaskEntity task;
    private final OnQueueChangedListener listener;
    private final BottomSheetDialog dialog;
    private final TaskSheetQueueBinding binding;
    private final TaskQueueAdapter adapter;

    private TaskQueueSheet(Context context, OutboundTaskEntity task, OnQueueChangedListener listener) {
        this.context = context.getApplicationContext();
        this.task = task;
        this.listener = listener;
        this.dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        this.binding = TaskSheetQueueBinding.inflate(LayoutInflater.from(context));
        this.adapter = new TaskQueueAdapter(this::removeItem);
        dialog.setContentView(binding.getRoot());
        binding.queueSheetTitle.setText(FormatUtil.orDash(task.name));
        binding.queueSheetSubtitle.setText("队列加载中…");
    }

    public static void show(Context context, OutboundTaskEntity task, OnQueueChangedListener listener) {
        if (context == null || task == null) {
            return;
        }
        new TaskQueueSheet(context, task, listener).present();
    }

    private void present() {
        binding.queueSheetList.setLayoutManager(new LinearLayoutManager(context));
        binding.queueSheetList.setAdapter(adapter);
        binding.queueSheetClose.setOnClickListener(v -> dialog.dismiss());
        load();
        dialog.show();
    }

    private void load() {
        TaskRepository.get(context).loadQueue(task.id, new RepositoryCallback<List<TaskQueueItemEntity>>() {
            @Override
            public void onSuccess(List<TaskQueueItemEntity> result) {
                List<TaskQueueItemEntity> queue = result == null ? new ArrayList<>() : result;
                if (queue.isEmpty()) {
                    bindRows(new ArrayList<>());
                    return;
                }
                List<Long> customerIds = new ArrayList<>();
                for (TaskQueueItemEntity item : queue) {
                    customerIds.add(item.customerId);
                }
                CustomerRepository.get(context).loadByIds(customerIds,
                        new RepositoryCallback<List<CustomerEntity>>() {
                            @Override
                            public void onSuccess(List<CustomerEntity> customers) {
                                Map<Long, CustomerEntity> byId = new HashMap<>();
                                if (customers != null) {
                                    for (CustomerEntity customer : customers) {
                                        byId.put(customer.id, customer);
                                    }
                                }
                                List<TaskQueueAdapter.Row> rows = new ArrayList<>();
                                for (TaskQueueItemEntity item : queue) {
                                    CustomerEntity customer = byId.get(item.customerId);
                                    rows.add(new TaskQueueAdapter.Row(item,
                                            customer == null ? "客户已删除" : customer.name,
                                            customer == null ? "" : customer.phone));
                                }
                                bindRows(rows);
                            }

                            @Override
                            public void onError(Throwable error) {
                                bindRows(new ArrayList<>());
                                Toast.makeText(context, "读取队列客户失败", Toast.LENGTH_SHORT).show();
                            }
                        });
            }

            @Override
            public void onError(Throwable error) {
                bindRows(new ArrayList<>());
                Toast.makeText(context, "读取队列失败", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void bindRows(List<TaskQueueAdapter.Row> rows) {
        adapter.submit(rows);
        boolean empty = rows.isEmpty();
        binding.queueSheetEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        binding.queueSheetList.setVisibility(empty ? View.GONE : View.VISIBLE);
        int pending = 0;
        for (TaskQueueAdapter.Row row : rows) {
            if (TaskQueueItemEntity.STATUS_PENDING.equals(row.item.callStatus)) {
                pending++;
            }
        }
        binding.queueSheetSubtitle.setText("共 " + rows.size() + " 位 · 待拨打 " + pending + " 位");
    }

    private void removeItem(TaskQueueItemEntity item) {
        TaskRepository.get(context).removeQueueItem(item.id, new RepositoryCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean result) {
                Toast.makeText(context, "已移出队列", Toast.LENGTH_SHORT).show();
                if (listener != null) {
                    listener.onQueueChanged();
                }
                load();
            }

            @Override
            public void onError(Throwable error) {
                Toast.makeText(context, "移出队列失败", Toast.LENGTH_SHORT).show();
            }
        });
    }
}
