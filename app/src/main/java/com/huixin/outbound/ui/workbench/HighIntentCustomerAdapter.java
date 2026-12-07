package com.huixin.outbound.ui.workbench;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.databinding.WbItemHighIntentCustomerBinding;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 意向分布页「高意向客户」列表：姓名 + 意向标签 + 脱敏号码/跟进状态 + 最近通话时间。
 */
public class HighIntentCustomerAdapter extends RecyclerView.Adapter<HighIntentCustomerAdapter.Holder> {

    public interface OnCustomerClickListener {
        void onCustomerClick(CustomerEntity customer);
    }

    private static final String NO_FOLLOW_STATUS = "未跟进";
    private static final String NEVER_CALLED = "未通话";

    private final List<CustomerEntity> items = new ArrayList<>();
    private final OnCustomerClickListener listener;

    public HighIntentCustomerAdapter(OnCustomerClickListener listener) {
        this.listener = listener;
    }

    public void submit(List<CustomerEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        WbItemHighIntentCustomerBinding binding = WbItemHighIntentCustomerBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        CustomerEntity item = items.get(position);
        holder.binding.hicName.setText(TextUtils.isEmpty(item.name) ? "未命名客户" : item.name);
        IntentGradeChip.apply(holder.binding.hicGrade, item.intentGrade);
        String follow = TextUtils.isEmpty(item.followStatus) ? NO_FOLLOW_STATUS : item.followStatus;
        holder.binding.hicMeta.setText(PhoneUtil.mask(item.phone) + " · " + follow);
        holder.binding.hicTime.setText(item.lastCallAt > 0
                ? TimeUtil.formatRelative(item.lastCallAt) : NEVER_CALLED);
        holder.binding.getRoot().setOnClickListener(v -> {
            if (listener != null) {
                listener.onCustomerClick(item);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {

        final WbItemHighIntentCustomerBinding binding;

        Holder(@NonNull WbItemHighIntentCustomerBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
