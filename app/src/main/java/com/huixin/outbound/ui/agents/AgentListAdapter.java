package com.huixin.outbound.ui.agents;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.databinding.AgentListItemBinding;
import com.huixin.outbound.ui.workbench.CallStatsQuery;
import com.huixin.outbound.util.FormatUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能体卡片列表适配器：卡片头部为启用开关，底部为「试听 / 修改 / ··· / 拨打」。
 */
class AgentListAdapter extends RecyclerView.Adapter<AgentListAdapter.Holder> {

    interface Listener {
        void onAudition(AgentEntity agent);

        void onEdit(AgentEntity agent);

        void onDial(AgentEntity agent);

        void onMore(AgentEntity agent);

        void onToggle(AgentEntity agent, boolean enabled);
    }

    private final List<AgentEntity> items = new ArrayList<>();
    private final Map<Long, CallStatsQuery.AgentTodayStats> stats = new HashMap<>();
    private final Listener listener;

    AgentListAdapter(Listener listener) {
        this.listener = listener;
    }

    void submit(List<AgentEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    /** 补充各智能体当日外呼量与接通率。 */
    void submitStats(Map<Long, CallStatsQuery.AgentTodayStats> data) {
        stats.clear();
        if (data != null) {
            stats.putAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(AgentListItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        AgentEntity agent = items.get(position);
        holder.binding.agentName.setText(FormatUtil.orDash(agent.name));
        // 与设计稿一致：第二行为「场景 · 方言」，音色与打断灵敏度在编辑页维护
        holder.binding.agentScenario.setText(FormatUtil.orDash(agent.scenario)
                + " · " + FormatUtil.orDash(agent.dialect));
        AgentAvatarLoader.load(holder.binding.agentAvatar, agent.avatarUri);
        holder.binding.agentOnlineDot.setBackgroundResource(agent.enabled
                ? R.drawable.bg_online_dot : R.drawable.bg_offline_dot);

        CallStatsQuery.AgentTodayStats today = stats.get(agent.id);
        int total = today == null ? 0 : today.total;
        int rate = today == null ? 0 : today.connectRate();
        holder.binding.agentTodayStats.setText("今日 " + total + " 通 · 接通率 " + rate + "%");

        holder.binding.agentEnabledSwitch.setOnCheckedChangeListener(null);
        holder.binding.agentEnabledSwitch.setChecked(agent.enabled);
        holder.binding.agentEnabledSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                listener.onToggle(agent, isChecked));

        holder.binding.agentAudition.setOnClickListener(v -> listener.onAudition(agent));
        holder.binding.agentEdit.setOnClickListener(v -> listener.onEdit(agent));
        holder.binding.agentDial.setAlpha(agent.enabled ? 1.0f : 0.45f);
        holder.binding.agentDial.setOnClickListener(v -> listener.onDial(agent));
        holder.binding.agentMore.setOnClickListener(v -> listener.onMore(agent));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final AgentListItemBinding binding;

        Holder(@NonNull AgentListItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
