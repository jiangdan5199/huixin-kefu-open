package com.huixin.outbound.ui.crm;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.databinding.CrmCustomerItemBinding;
import com.huixin.outbound.util.FormatUtil;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 客户卡片列表适配器：默认不显示勾选框，仅在「批量管理」开启后进入多选态。
 */
class CrmCustomerAdapter extends RecyclerView.Adapter<CrmCustomerAdapter.Holder> {

    interface Listener {
        void onDetail(CustomerEntity customer);

        void onDial(CustomerEntity customer);

        void onMore(CustomerEntity customer);

        void onChecked(CustomerEntity customer, boolean checked);
    }

    private final List<CustomerEntity> items = new ArrayList<>();
    private final Set<Long> selected = new LinkedHashSet<>();
    private final Listener listener;
    private boolean batchMode;

    CrmCustomerAdapter(Listener listener) {
        this.listener = listener;
    }

    void submit(List<CustomerEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    void setBatchMode(boolean enabled) {
        batchMode = enabled;
        notifyDataSetChanged();
    }

    void setSelectedIds(Set<Long> ids) {
        selected.clear();
        if (ids != null) {
            selected.addAll(ids);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(CrmCustomerItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        CustomerEntity customer = items.get(position);
        holder.binding.crmName.setText(FormatUtil.orDash(customer.name));
        CrmOptions.applyGradeBadge(holder.binding.crmGradeChip, customer.intentGrade, true);

        holder.binding.crmLastCall.setText(customer.lastCallAt > 0
                ? TimeUtil.formatRelative(customer.lastCallAt) : "未拨打");
        // 与设计稿一致：号码 · 城市 · 标签 单行展示，预算与备注留在客户档案里
        holder.binding.crmPhoneLine.setText(metaLine(customer));

        holder.binding.crmCheck.setVisibility(batchMode ? View.VISIBLE : View.GONE);
        holder.binding.crmCheck.setOnCheckedChangeListener(null);
        holder.binding.crmCheck.setChecked(selected.contains(customer.id));
        holder.binding.crmCheck.setOnCheckedChangeListener(
                (buttonView, isChecked) -> listener.onChecked(customer, isChecked));

        holder.binding.crmHeaderRow.setOnClickListener(v -> {
            if (batchMode) {
                holder.binding.crmCheck.setChecked(!holder.binding.crmCheck.isChecked());
            } else {
                listener.onDetail(customer);
            }
        });
        holder.binding.crmCardRoot.setOnClickListener(v -> {
            if (batchMode) {
                holder.binding.crmCheck.setChecked(!holder.binding.crmCheck.isChecked());
            } else {
                listener.onDetail(customer);
            }
        });
        holder.binding.crmMore.setOnClickListener(v -> listener.onMore(customer));
        holder.binding.crmDetailAction.setOnClickListener(v -> listener.onDetail(customer));
        holder.binding.crmDial.setOnClickListener(v -> listener.onDial(customer));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    /** 卡片第二行：脱敏号码 · 城市 · 标签（均为空时给出占位）。 */
    private static String metaLine(CustomerEntity customer) {
        StringBuilder builder = new StringBuilder(PhoneUtil.mask(customer.phone));
        Map<String, String> vars = JsonUtil.toStringMap(customer.customVarsJson);
        String city = vars == null ? null : vars.get("城市");
        if (city != null && !city.trim().isEmpty()) {
            builder.append(" · ").append(city.trim());
        }
        if (customer.tag != null && !customer.tag.trim().isEmpty()) {
            builder.append(" · ").append(customer.tag.trim());
        }
        return builder.toString();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final CrmCustomerItemBinding binding;

        Holder(@NonNull CrmCustomerItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
