package com.huixin.outbound.ui.tasks;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.data.repository.TaskRepository;
import com.huixin.outbound.databinding.TaskSheetDetailBinding;
import com.huixin.outbound.util.FormatUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 任务详情弹窗：进度、统计、备注、队列成员（呼出 / 录音）与队列管理入口。
 */
public final class TaskDetailSheet {

    public interface OnOpenQueueListener {
        void onOpenQueue(OutboundTaskEntity task);
    }

    public interface OnDialListener {
        void onDial(CustomerEntity customer);
    }

    public interface OnOpenRecordListener {
        void onOpenRecord(long recordId);
    }

    private TaskDetailSheet() {
    }

    public static void show(Context context, OutboundTaskEntity task, String agentName,
                            OnOpenQueueListener queueListener, OnDialListener dialListener,
                            OnOpenRecordListener recordListener) {
        if (context == null || task == null) {
            return;
        }
        BottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        TaskSheetDetailBinding binding = TaskSheetDetailBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());

        binding.detailTitle.setText(FormatUtil.orDash(task.name));
        TaskProgress.applyStatusChip(binding.detailStatusChip, task.status);
        binding.detailSubtitle.setText((agentName == null || agentName.isEmpty() ? "未指派智能体" : agentName)
                + " · " + FormatUtil.orDash(task.scheduleWindow));

        int percent = TaskProgress.percentOf(task);
        binding.detailProgressText.setText("已呼 " + task.calledCount + " / " + task.totalCount + " 位");
        binding.detailProgressPercent.setText(FormatUtil.percent(task.calledCount, task.totalCount));
        TaskProgress.bindProgress(binding.detailProgressFill, binding.detailProgressRest, percent);

        binding.detailStats.setText("接通 " + task.connectedCount + " 位 · 高意向 "
                + task.highIntentCount + " 位");
        binding.detailPolicy.setText("间隔 " + task.intervalMinSec + "~" + task.intervalMaxSec
                + " 秒 · " + FormatUtil.orDash(task.retryPolicy));
        if (task.note == null || task.note.trim().isEmpty()) {
            binding.detailNote.setVisibility(View.GONE);
        } else {
            binding.detailNote.setVisibility(View.VISIBLE);
            binding.detailNote.setText("备注：" + task.note);
        }

        TaskMemberAdapter memberAdapter = new TaskMemberAdapter(new TaskMemberAdapter.Listener() {
            @Override
            public void onDial(CustomerEntity customer) {
                dialog.dismiss();
                if (dialListener != null) {
                    dialListener.onDial(customer);
                }
            }

            @Override
            public void onOpenRecord(CustomerEntity customer) {
                openRecord(context, customer, dialog, recordListener);
            }
        });
        binding.detailMemberList.setLayoutManager(new LinearLayoutManager(context));
        binding.detailMemberList.setAdapter(memberAdapter);

        binding.detailClose.setOnClickListener(v -> dialog.dismiss());
        binding.detailCloseBottom.setOnClickListener(v -> dialog.dismiss());
        binding.detailQueue.setOnClickListener(v -> {
            dialog.dismiss();
            if (queueListener != null) {
                queueListener.onOpenQueue(task);
            }
        });
        dialog.show();

        loadMembers(context, task, binding, memberAdapter);
    }

    private static void loadMembers(Context context, OutboundTaskEntity task,
                                    TaskSheetDetailBinding binding, TaskMemberAdapter adapter) {
        TaskRepository.get(context).loadQueue(task.id, new RepositoryCallback<List<TaskQueueItemEntity>>() {
            @Override
            public void onSuccess(List<TaskQueueItemEntity> result) {
                List<TaskQueueItemEntity> queue = result == null ? new ArrayList<>() : result;
                if (queue.isEmpty()) {
                    bindMembers(task, binding, adapter, new ArrayList<>());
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
                                List<TaskMemberAdapter.Row> rows = new ArrayList<>();
                                for (TaskQueueItemEntity item : queue) {
                                    rows.add(new TaskMemberAdapter.Row(item, byId.get(item.customerId)));
                                }
                                bindMembers(task, binding, adapter, rows);
                            }

                            @Override
                            public void onError(Throwable error) {
                                bindMembers(task, binding, adapter, new ArrayList<>());
                                Toast.makeText(context, "读取队列客户失败", Toast.LENGTH_SHORT).show();
                            }
                        });
            }

            @Override
            public void onError(Throwable error) {
                bindMembers(task, binding, adapter, new ArrayList<>());
                Toast.makeText(context, "读取队列失败", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private static void bindMembers(OutboundTaskEntity task, TaskSheetDetailBinding binding,
                                    TaskMemberAdapter adapter, List<TaskMemberAdapter.Row> rows) {
        adapter.submit(rows);
        boolean empty = rows.isEmpty();
        binding.detailMemberList.setVisibility(empty ? View.GONE : View.VISIBLE);
        binding.detailMemberEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        int total = rows.size();
        int attempted = 0;
        int connected = 0;
        for (TaskMemberAdapter.Row row : rows) {
            if (row.attempted()) {
                attempted++;
            }
            if (row.connected()) {
                connected++;
            }
        }
        int percent = total <= 0 ? 0 : Math.max(0, Math.min(100, Math.round(attempted * 100f / total)));
        binding.detailProgressText.setText("已呼 " + attempted + " / " + total + " 位");
        binding.detailProgressPercent.setText(FormatUtil.percent(attempted, total));
        TaskProgress.bindProgress(binding.detailProgressFill, binding.detailProgressRest, percent);
        binding.detailStats.setText("接通 " + connected + " 位 · 高意向 "
                + Math.min(task.highIntentCount, connected) + " 位");
        binding.detailMemberLabel.setText("队列客户（共 " + total + " 位 · 已呼 " + attempted + " 位）");
    }

    private static void openRecord(Context context, CustomerEntity customer,
                                   BottomSheetDialog dialog, OnOpenRecordListener listener) {
        if (listener == null) {
            return;
        }
        CallRepository.get(context).loadRecordByPhone(customer.phone,
                new RepositoryCallback<CallRecordEntity>() {
                    @Override
                    public void onSuccess(CallRecordEntity record) {
                        if (record == null) {
                            Toast.makeText(context, "该客户暂无通话录音", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        dialog.dismiss();
                        listener.onOpenRecord(record.id);
                    }

                    @Override
                    public void onError(Throwable error) {
                        Toast.makeText(context, "读取通话记录失败", Toast.LENGTH_SHORT).show();
                    }
                });
    }
}
