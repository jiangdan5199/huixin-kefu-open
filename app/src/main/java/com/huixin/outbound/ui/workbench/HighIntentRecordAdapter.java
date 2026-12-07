package com.huixin.outbound.ui.workbench;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.databinding.WbItemHighIntentRecordBinding;

import java.util.ArrayList;
import java.util.List;

/**
 * 意向分布页「高意向录音速查（A/B 类）」列表：客户名 + 意向标签 + 意向说明 + 「听录音」入口。
 */
public class HighIntentRecordAdapter extends RecyclerView.Adapter<HighIntentRecordAdapter.Holder> {

    public interface OnRecordClickListener {
        void onRecordClick(CallRecordEntity record);
    }

    private static final String NO_REASON = "暂无意向说明";

    private final List<CallRecordEntity> items = new ArrayList<>();
    private final OnRecordClickListener listener;

    public HighIntentRecordAdapter(OnRecordClickListener listener) {
        this.listener = listener;
    }

    public void submit(List<CallRecordEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        WbItemHighIntentRecordBinding binding = WbItemHighIntentRecordBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        CallRecordEntity item = items.get(position);
        holder.binding.hirName.setText(TextUtils.isEmpty(item.customerName) ? "未命名客户" : item.customerName);
        IntentGradeChip.apply(holder.binding.hirGrade, item.latestIntent);
        String reason = item.intentEvolution;
        holder.binding.hirReason.setText(TextUtils.isEmpty(reason) ? NO_REASON : reason);
        holder.binding.hirPlay.setOnClickListener(v -> {
            if (listener != null) {
                listener.onRecordClick(item);
            }
        });
        holder.binding.getRoot().setOnClickListener(v -> {
            if (listener != null) {
                listener.onRecordClick(item);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {

        final WbItemHighIntentRecordBinding binding;

        Holder(@NonNull WbItemHighIntentRecordBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
