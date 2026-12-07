package com.huixin.outbound.ui.agents;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.databinding.AgentFormStageItemBinding;
import com.huixin.outbound.util.FormatUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 主线阶段列表适配器：支持上移 / 下移 / 编辑 / 删除。
 */
class AgentStageAdapter extends RecyclerView.Adapter<AgentStageAdapter.Holder> {

    interface Listener {
        void onMove(int index, int delta);

        void onEdit(int index);

        void onDelete(int index);
    }

    private final List<AgentStageEntity> items = new ArrayList<>();
    private final Listener listener;

    AgentStageAdapter(Listener listener) {
        this.listener = listener;
    }

    void submit(List<AgentStageEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(AgentFormStageItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        AgentStageEntity stage = items.get(position);
        holder.binding.stageIndex.setText(String.valueOf(position + 1));
        holder.binding.stageName.setText(FormatUtil.orDash(stage.stageName));
        if (stage.targetSlots == null || stage.targetSlots.trim().isEmpty()) {
            holder.binding.stageSlots.setVisibility(View.GONE);
        } else {
            holder.binding.stageSlots.setVisibility(View.VISIBLE);
            holder.binding.stageSlots.setText(stage.targetSlots);
        }
        holder.binding.stagePrompt.setText(FormatUtil.orDash(stage.stagePrompt));
        String condition = stage.advanceCondition == null || stage.advanceCondition.trim().isEmpty()
                ? "目标达成自动下一步" : stage.advanceCondition;
        holder.binding.stageCondition.setText("推进条件：" + condition);

        boolean canMoveUp = position > 0;
        boolean canMoveDown = position < items.size() - 1;
        holder.binding.stageUp.setEnabled(canMoveUp);
        holder.binding.stageUp.setAlpha(canMoveUp ? 1f : 0.4f);
        holder.binding.stageDown.setEnabled(canMoveDown);
        holder.binding.stageDown.setAlpha(canMoveDown ? 1f : 0.4f);

        holder.binding.stageUp.setOnClickListener(v -> listener.onMove(position, -1));
        holder.binding.stageDown.setOnClickListener(v -> listener.onMove(position, 1));
        holder.binding.stageEdit.setOnClickListener(v -> listener.onEdit(position));
        holder.binding.stageDelete.setOnClickListener(v -> listener.onDelete(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final AgentFormStageItemBinding binding;

        Holder(@NonNull AgentFormStageItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
