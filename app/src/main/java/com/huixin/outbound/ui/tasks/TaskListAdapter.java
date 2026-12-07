package com.huixin.outbound.ui.tasks;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.databinding.TaskListItemBinding;
import com.huixin.outbound.ui.agents.AgentAvatarLoader;
import com.huixin.outbound.util.FormatUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 外呼任务卡片列表适配器。
 */
class TaskListAdapter extends RecyclerView.Adapter<TaskListAdapter.Holder> {

    interface Listener {
        void onDetail(OutboundTaskEntity task);

        void onQueue(OutboundTaskEntity task);

        void onToggle(OutboundTaskEntity task);

        void onMore(OutboundTaskEntity task);
    }

    private final List<OutboundTaskEntity> items = new ArrayList<>();
    private final Map<Long, AgentEntity> agents = new HashMap<>();
    private final Listener listener;

    TaskListAdapter(Listener listener) {
        this.listener = listener;
    }

    void submit(List<OutboundTaskEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    void setAgents(Map<Long, AgentEntity> agentMap) {
        agents.clear();
        if (agentMap != null) {
            agents.putAll(agentMap);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(TaskListItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        OutboundTaskEntity task = items.get(position);
        AgentEntity agent = agents.get(task.agentId);

        holder.binding.taskName.setText(FormatUtil.orDash(task.name));
        TaskProgress.applyStatusChip(holder.binding.taskStatusChip, task.status);
        holder.binding.taskAgentLine.setText((agent == null ? "未指派智能体" : FormatUtil.orDash(agent.shortName))
                + " · " + FormatUtil.orDash(task.scheduleWindow));
        AgentAvatarLoader.load(holder.binding.taskAgentAvatar, agent == null ? "" : agent.avatarUri);

        int percent = TaskProgress.percentOf(task);
        // 与设计稿一致：单行「已呼 x / y 位 · 接通 a · 高意向 b」+ 右侧百分比 + 进度条
        holder.binding.taskProgressText.setText("已呼 " + task.calledCount + " / " + task.totalCount
                + " 位 · 接通 " + task.connectedCount + " · 高意向 " + task.highIntentCount + " 位");
        holder.binding.taskProgressPercent.setText(FormatUtil.percent(task.calledCount, task.totalCount));
        TaskProgress.bindProgress(holder.binding.taskProgressFill, holder.binding.taskProgressRest, percent);

        boolean done = OutboundTaskEntity.STATUS_DONE.equals(task.status);
        holder.binding.taskToggle.setVisibility(done ? View.GONE : View.VISIBLE);
        holder.binding.taskArchived.setVisibility(done ? View.VISIBLE : View.GONE);
        if (!done) {
            TaskProgress.applyToggle(holder.binding.taskToggle, task.status);
        }

        holder.binding.taskCardRoot.setOnClickListener(v -> listener.onDetail(task));
        holder.binding.taskQueue.setOnClickListener(v -> listener.onQueue(task));
        holder.binding.taskToggle.setOnClickListener(v -> listener.onToggle(task));
        holder.binding.taskMore.setOnClickListener(v -> listener.onMore(task));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TaskListItemBinding binding;

        Holder(@NonNull TaskListItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
