package com.huixin.outbound.ui.agents;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.databinding.AgentFormKbItemBinding;
import com.huixin.outbound.util.FormatUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 挂载知识库多选列表适配器。
 */
class AgentKbAdapter extends RecyclerView.Adapter<AgentKbAdapter.Holder> {

    interface Listener {
        void onToggle(long docId, boolean checked);
    }

    private final List<KnowledgeDocEntity> items = new ArrayList<>();
    private final Set<Long> selected;
    private final Listener listener;

    AgentKbAdapter(Set<Long> selected, Listener listener) {
        this.selected = selected;
        this.listener = listener;
    }

    void submit(List<KnowledgeDocEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(AgentFormKbItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        KnowledgeDocEntity doc = items.get(position);
        boolean checked = selected.contains(doc.id);
        holder.binding.kbTitle.setText(FormatUtil.orDash(doc.title));
        holder.binding.kbType.setText(FormatUtil.orDash(doc.docType));
        holder.binding.kbRow.setBackgroundResource(checked ? R.drawable.bg_chip_brand : R.drawable.bg_row_clickable);

        holder.binding.kbCheck.setOnCheckedChangeListener(null);
        holder.binding.kbCheck.setChecked(checked);
        holder.binding.kbCheck.setOnCheckedChangeListener((buttonView, isChecked) -> listener.onToggle(doc.id, isChecked));
        holder.binding.kbRow.setOnClickListener(v -> holder.binding.kbCheck.setChecked(!checked));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final AgentFormKbItemBinding binding;

        Holder(@NonNull AgentFormKbItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
