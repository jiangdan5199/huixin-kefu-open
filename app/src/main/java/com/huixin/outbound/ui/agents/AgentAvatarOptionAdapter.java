package com.huixin.outbound.ui.agents;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.databinding.AgentFormAvatarItemBinding;

import java.util.ArrayList;
import java.util.List;

/**
 * 内置默认头像横向选择列表。
 */
class AgentAvatarOptionAdapter extends RecyclerView.Adapter<AgentAvatarOptionAdapter.Holder> {

    interface Listener {
        void onPick(String resourceName);
    }

    private final List<String[]> options = new ArrayList<>();
    private final Listener listener;
    private String selected = "";

    AgentAvatarOptionAdapter(String[][] builtInOptions, Listener listener) {
        this.listener = listener;
        for (String[] option : builtInOptions) {
            this.options.add(option);
        }
    }

    void setSelected(String value) {
        this.selected = value == null ? "" : value;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(AgentFormAvatarItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        String[] option = options.get(position);
        String resourceName = option[0];
        holder.binding.avatarOptionName.setText(option[1]);
        AgentAvatarLoader.load(holder.binding.avatarOptionImage, resourceName);
        boolean active = resourceName.equals(selected);
        holder.binding.avatarOptionRoot.setBackgroundResource(active ? R.drawable.bg_chip_brand : 0);
        holder.binding.avatarOptionRoot.setOnClickListener(v -> listener.onPick(resourceName));
    }

    @Override
    public int getItemCount() {
        return options.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final AgentFormAvatarItemBinding binding;

        Holder(@NonNull AgentFormAvatarItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
