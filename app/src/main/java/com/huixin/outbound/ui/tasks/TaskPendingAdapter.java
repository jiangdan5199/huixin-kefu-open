package com.huixin.outbound.ui.tasks;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.databinding.TaskFormPendingItemBinding;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 任务新建页「待导入名单」预览适配器（CSV 解析结果与手工录入共用）。
 */
class TaskPendingAdapter extends RecyclerView.Adapter<TaskPendingAdapter.Holder> {

    interface Listener {
        void onRemove(int index);
    }

    /** 待导入行。 */
    static final class Row {
        final CustomerEntity customer;
        final String source;

        Row(CustomerEntity customer, String source) {
            this.customer = customer;
            this.source = source;
        }
    }

    private final List<Row> items = new ArrayList<>();
    private final Listener listener;

    TaskPendingAdapter(Listener listener) {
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
        return new Holder(TaskFormPendingItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        Row row = items.get(position);
        holder.binding.pendingName.setText(FormatUtil.orDash(row.customer.name));
        holder.binding.pendingMeta.setText(PhoneUtil.mask(row.customer.phone) + " · " + row.source);
        holder.binding.pendingRemove.setOnClickListener(v -> listener.onRemove(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TaskFormPendingItemBinding binding;

        Holder(@NonNull TaskFormPendingItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
