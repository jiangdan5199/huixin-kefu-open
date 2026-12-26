package com.huixin.outbound.ui.tasks;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;
import com.huixin.outbound.databinding.TaskSheetMemberItemBinding;
import com.huixin.outbound.ui.crm.CrmOptions;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 任务详情弹窗的队列成员列表：姓名 + 意向等级 + 号码与呼叫状态，支持「录音 / 呼出」。
 */
class TaskMemberAdapter extends RecyclerView.Adapter<TaskMemberAdapter.Holder> {

    interface Listener {
        void onDial(CustomerEntity customer);

        void onOpenRecord(CustomerEntity customer);
    }

    /** 队列成员行：队列项 + 客户信息。 */
    static final class Row {
        final TaskQueueItemEntity item;
        final CustomerEntity customer;

        Row(TaskQueueItemEntity item, CustomerEntity customer) {
            this.item = item;
            this.customer = customer;
        }

        boolean attempted() {
            return !TaskQueueItemEntity.STATUS_PENDING.equals(item.callStatus);
        }

        boolean connected() {
            return TaskQueueItemEntity.STATUS_CONNECTED.equals(item.callStatus);
        }
    }

    private final List<Row> items = new ArrayList<>();
    private final Listener listener;

    TaskMemberAdapter(Listener listener) {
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
        return new Holder(TaskSheetMemberItemBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        Row row = items.get(position);
        CustomerEntity customer = row.customer;
        holder.binding.memberName.setText(customer == null ? "客户已删除" : FormatUtil.orDash(customer.name));
        CrmOptions.applyGradeChip(holder.binding.memberGrade,
                customer == null ? "" : customer.intentGrade);

        String phone = customer == null || customer.phone == null || customer.phone.isEmpty()
                ? "号码缺失" : PhoneUtil.mask(customer.phone);
        holder.binding.memberMeta.setText(phone + " · " + statusLabel(row.item.callStatus));

        holder.binding.memberRecord.setVisibility(row.connected() ? View.VISIBLE : View.GONE);
        holder.binding.memberRecord.setOnClickListener(v -> {
            if (customer != null) {
                listener.onOpenRecord(customer);
            }
        });
        holder.binding.memberDial.setOnClickListener(v -> {
            if (customer != null) {
                listener.onDial(customer);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static String statusLabel(String callStatus) {
        if (TaskQueueItemEntity.STATUS_DIALING.equals(callStatus)) {
            return "拨号中";
        }
        if (TaskQueueItemEntity.STATUS_CONNECTED.equals(callStatus)) {
            return "已接通";
        }
        if (TaskQueueItemEntity.STATUS_MISSED.equals(callStatus)) {
            return "未接通";
        }
        if (TaskQueueItemEntity.STATUS_SKIPPED.equals(callStatus)) {
            return "已跳过";
        }
        return "待拨打";
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TaskSheetMemberItemBinding binding;

        Holder(@NonNull TaskSheetMemberItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
