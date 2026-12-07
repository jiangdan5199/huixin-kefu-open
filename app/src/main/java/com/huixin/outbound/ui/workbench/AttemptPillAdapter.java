package com.huixin.outbound.ui.workbench;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.databinding.WbItemAttemptPillBinding;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 多次呼叫时间轴：横向胶囊，展示「第 N 次 + 接通状态/时长 + 呼叫时间」。
 */
public class AttemptPillAdapter extends RecyclerView.Adapter<AttemptPillAdapter.Holder> {

    public interface OnAttemptSelectedListener {
        void onAttemptSelected(int index, CallAttemptEntity attempt);
    }

    private final List<CallAttemptEntity> items = new ArrayList<>();
    private final OnAttemptSelectedListener listener;
    private int selectedIndex;

    public AttemptPillAdapter(OnAttemptSelectedListener listener) {
        this.listener = listener;
    }

    public void submit(List<CallAttemptEntity> data, int selected) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        selectedIndex = selected < 0 || selected >= items.size() ? 0 : selected;
        notifyDataSetChanged();
    }

    public void setSelectedIndex(int index) {
        if (index == selectedIndex || index < 0 || index >= items.size()) {
            return;
        }
        int previous = selectedIndex;
        selectedIndex = index;
        notifyItemChanged(previous);
        notifyItemChanged(index);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        WbItemAttemptPillBinding binding = WbItemAttemptPillBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        CallAttemptEntity item = items.get(position);
        boolean active = position == selectedIndex;
        boolean connected = CallAttemptEntity.STATUS_CONNECTED.equals(item.status);

        holder.binding.attemptSeq.setText("第 " + Math.max(1, item.seqNo) + " 次");
        holder.binding.attemptStatus.setText(connected
                ? TimeUtil.formatDuration(item.durationSec) : "未接通");
        holder.binding.attemptTime.setText(item.calledAt > 0 ? TimeUtil.formatRelative(item.calledAt) : "—");

        if (active) {
            holder.binding.getRoot().setBackgroundResource(R.drawable.bg_btn_primary);
            int onBrand = holder.itemView.getContext().getColor(R.color.ink_on_brand);
            holder.binding.attemptSeq.setTextColor(onBrand);
            holder.binding.attemptStatus.setBackgroundResource(0);
            holder.binding.attemptStatus.setTextColor(onBrand);
            holder.binding.attemptTime.setTextColor(onBrand);
            holder.binding.attemptTime.setAlpha(0.8f);
        } else {
            holder.binding.getRoot().setBackgroundResource(R.drawable.bg_chip_neutral);
            holder.binding.attemptSeq.setTextColor(holder.itemView.getContext().getColor(R.color.ink_primary));
            holder.binding.attemptStatus.setBackgroundResource(connected
                    ? R.drawable.bg_chip_green : R.drawable.bg_chip_danger);
            holder.binding.attemptStatus.setTextColor(holder.itemView.getContext().getColor(connected
                    ? R.color.semantic_green : R.color.semantic_danger));
            holder.binding.attemptTime.setTextColor(holder.itemView.getContext().getColor(R.color.ink_muted));
            holder.binding.attemptTime.setAlpha(1f);
        }

        holder.binding.getRoot().setOnClickListener(v -> {
            int index = holder.getBindingAdapterPosition();
            if (index == RecyclerView.NO_POSITION || listener == null) {
                return;
            }
            setSelectedIndex(index);
            listener.onAttemptSelected(index, items.get(index));
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {

        final WbItemAttemptPillBinding binding;

        Holder(@NonNull WbItemAttemptPillBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
