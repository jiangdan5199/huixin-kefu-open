package com.huixin.outbound.ui.tasks;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.databinding.TaskSheetQueueItemBinding;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 任务拨打队列列表适配器：展示客户姓名 / 号码 / 状态 / 重试次数，并支持单条移出队列。
 */
class TaskQueueAdapter extends RecyclerView.Adapter<TaskQueueAdapter.Holder> {

    interface Listener {
        void onRemove(TaskQueueItemEntity item);
    }

    /** 队列项 + 客户展示信息。 */
    static final class Row {
        final TaskQueueItemEntity item;
        final String customerName;
        final String phone;

        Row(TaskQueueItemEntity item, String customerName, String phone) {
            this.item = item;
            this.customerName = customerName;
            this.phone = phone;
        }
    }

    private final List<Row> items = new ArrayList<>();
    private final Listener listener;

    TaskQueueAdapter(Listener listener) {
        this.listener = listener;
    }

    void submit(List<Row> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(TaskSheetQueueItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        Row row = items.get(position);
        holder.binding.queueItemName.setText(FormatUtil.orDash(row.customerName));
        applyStatusChip(holder.binding.queueItemStatus, row.item.callStatus);

        StringBuilder meta = new StringBuilder();
        meta.append(row.phone == null || row.phone.isEmpty() ? "号码缺失" : PhoneUtil.mask(row.phone));
        if (row.item.retryCount > 0) {
            meta.append(" · 重试 ").append(row.item.retryCount).append(" 次");
        }
        if (row.item.nextRetryAt > 0) {
            meta.append(" · 下次重呼 ").append(TimeUtil.formatRelative(row.item.nextRetryAt));
        }
        holder.binding.queueItemMeta.setText(meta.toString());
        holder.binding.queueItemRemove.setOnClickListener(v -> listener.onRemove(row.item));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private static void applyStatusChip(android.widget.TextView view, String callStatus) {
        int backgroundRes;
        int colorRes;
        String label;
        if (TaskQueueItemEntity.STATUS_DIALING.equals(callStatus)) {
            backgroundRes = R.drawable.bg_chip_brand;
            colorRes = R.color.brand_primary;
            label = "拨号中";
        } else if (TaskQueueItemEntity.STATUS_CONNECTED.equals(callStatus)) {
            backgroundRes = R.drawable.bg_chip_green;
            colorRes = R.color.semantic_green;
            label = "已接通";
        } else if (TaskQueueItemEntity.STATUS_MISSED.equals(callStatus)) {
            backgroundRes = R.drawable.bg_chip_danger;
            colorRes = R.color.semantic_danger;
            label = "未接通";
        } else if (TaskQueueItemEntity.STATUS_SKIPPED.equals(callStatus)) {
            backgroundRes = R.drawable.bg_chip_neutral;
            colorRes = R.color.ink_muted;
            label = "已跳过";
        } else {
            backgroundRes = R.drawable.bg_chip_neutral;
            colorRes = R.color.ink_secondary;
            label = "待拨打";
        }
        view.setText(label);
        view.setBackgroundResource(backgroundRes);
        view.setTextColor(view.getContext().getColor(colorRes));
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TaskSheetQueueItemBinding binding;

        Holder(@NonNull TaskSheetQueueItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
