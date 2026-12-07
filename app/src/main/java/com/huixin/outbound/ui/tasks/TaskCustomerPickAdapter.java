package com.huixin.outbound.ui.tasks;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.databinding.TaskFormCustomerItemBinding;
import com.huixin.outbound.ui.crm.CrmOptions;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.PhoneUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 任务新建页「客户库多选」列表适配器。
 */
class TaskCustomerPickAdapter extends RecyclerView.Adapter<TaskCustomerPickAdapter.Holder> {

    interface Listener {
        void onToggle(CustomerEntity customer, boolean checked);
    }

    private final List<CustomerEntity> items = new ArrayList<>();
    private final Map<Long, CustomerEntity> selected;
    private final Listener listener;

    TaskCustomerPickAdapter(Map<Long, CustomerEntity> selected, Listener listener) {
        this.selected = selected;
        this.listener = listener;
    }

    void submit(List<CustomerEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(TaskFormCustomerItemBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        CustomerEntity customer = items.get(position);
        boolean checked = selected.containsKey(customer.id);
        holder.binding.customerPickName.setText(FormatUtil.orDash(customer.name));
        holder.binding.customerPickPhone.setText(PhoneUtil.mask(customer.phone)
                + (customer.tag == null || customer.tag.isEmpty() ? "" : " · " + customer.tag));
        CrmOptions.applyGradeChip(holder.binding.customerPickGrade, customer.intentGrade);

        holder.binding.customerPickCheck.setOnCheckedChangeListener(null);
        holder.binding.customerPickCheck.setChecked(checked);
        holder.binding.customerPickCheck.setOnCheckedChangeListener(
                (buttonView, isChecked) -> listener.onToggle(customer, isChecked));
        holder.binding.customerPickRoot.setOnClickListener(v -> {
            boolean next = !holder.binding.customerPickCheck.isChecked();
            holder.binding.customerPickCheck.setChecked(next);
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TaskFormCustomerItemBinding binding;

        Holder(@NonNull TaskFormCustomerItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
