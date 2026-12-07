package com.huixin.outbound.ui.agents;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.databinding.AgentFormIntentItemBinding;
import com.huixin.outbound.util.FormatUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局意图列表适配器：启用开关 + 修改 / 删除。
 */
class AgentIntentAdapter extends RecyclerView.Adapter<AgentIntentAdapter.Holder> {

    interface Listener {
        void onToggle(int index, boolean enabled);

        void onEdit(int index);

        void onDelete(int index);
    }

    private final List<AgentGlobalIntentEntity> items = new ArrayList<>();
    private final Listener listener;

    AgentIntentAdapter(Listener listener) {
        this.listener = listener;
    }

    void submit(List<AgentGlobalIntentEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(AgentFormIntentItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        AgentGlobalIntentEntity intent = items.get(position);
        holder.binding.intentName.setText(FormatUtil.orDash(intent.intentName));
        IntentActions.applyChip(holder.binding.intentActionChip, intent.actionType);
        holder.binding.intentTriggers.setText("触发词：" + FormatUtil.orDash(intent.triggerExamples));
        holder.binding.intentPrompt.setText(FormatUtil.orDash(intent.responsePrompt));

        holder.binding.intentEnabled.setOnCheckedChangeListener(null);
        holder.binding.intentEnabled.setChecked(intent.enabled);
        holder.binding.intentEnabled.setOnCheckedChangeListener((buttonView, isChecked) -> {
            intent.enabled = isChecked;
            listener.onToggle(position, isChecked);
        });

        holder.binding.intentEdit.setOnClickListener(v -> listener.onEdit(position));
        holder.binding.intentDelete.setOnClickListener(v -> listener.onDelete(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final AgentFormIntentItemBinding binding;

        Holder(@NonNull AgentFormIntentItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
