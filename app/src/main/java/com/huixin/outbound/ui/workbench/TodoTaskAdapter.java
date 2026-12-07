package com.huixin.outbound.ui.workbench;

import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.databinding.WbItemTodoTaskBinding;
import com.huixin.outbound.ui.agents.AgentAvatarLoader;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台「待办任务」列表：智能体头像 + 任务名 + 「智能体 · 状态」+ 启动/暂停按钮 + 进度与高意向统计。
 */
public class TodoTaskAdapter extends RecyclerView.Adapter<TodoTaskAdapter.Holder> {

    public interface OnTaskClickListener {
        void onTaskClick(OutboundTaskEntity task);
    }

    public interface OnTaskToggleListener {
        void onTaskToggle(OutboundTaskEntity task);
    }

    /** 任务执行智能体的展示信息。 */
    public static final class AgentBrief {
        public final String shortName;
        public final String avatarUri;

        public AgentBrief(String shortName, String avatarUri) {
            this.shortName = shortName == null ? "" : shortName;
            this.avatarUri = avatarUri == null ? "" : avatarUri;
        }
    }

    private final List<OutboundTaskEntity> items = new ArrayList<>();
    private final Map<Long, AgentBrief> agents = new HashMap<>();
    private final OnTaskClickListener clickListener;
    private final OnTaskToggleListener toggleListener;

    public TodoTaskAdapter(OnTaskClickListener clickListener, OnTaskToggleListener toggleListener) {
        this.clickListener = clickListener;
        this.toggleListener = toggleListener;
    }

    public void submit(List<OutboundTaskEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    /** 补充智能体头像与简称，用于渲染任务卡片。 */
    public void submitAgents(Map<Long, AgentBrief> data) {
        agents.clear();
        if (data != null) {
            agents.putAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        WbItemTodoTaskBinding binding = WbItemTodoTaskBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        OutboundTaskEntity item = items.get(position);
        AgentBrief brief = agents.get(item.agentId);
        boolean running = OutboundTaskEntity.STATUS_RUNNING.equals(item.status);

        holder.binding.todoName.setText(item.name);
        String agentName = brief == null || brief.shortName.isEmpty() ? "未指定智能体" : brief.shortName;
        holder.binding.todoMeta.setText(agentName + " · " + (running ? "正在自动拨打" : "已暂停"));
        AgentAvatarLoader.load(holder.binding.todoAvatar, brief == null ? "" : brief.avatarUri);

        int colorRes = running ? R.color.semantic_amber : R.color.semantic_green;
        int color = ContextCompat.getColor(holder.itemView.getContext(), colorRes);
        holder.binding.todoToggle.setText(running ? "暂停" : "启动");
        holder.binding.todoToggle.setTextColor(color);
        holder.binding.todoToggle.setBackgroundResource(running
                ? R.drawable.bg_chip_amber : R.drawable.bg_chip_green);
        holder.binding.todoToggle.setCompoundDrawablesRelativeWithIntrinsicBounds(
                running ? R.drawable.ic_pause : R.drawable.ic_play, 0, 0, 0);
        holder.binding.todoToggle.setCompoundDrawableTintList(ColorStateList.valueOf(color));

        int total = Math.max(item.totalCount, 0);
        int called = Math.max(0, Math.min(item.calledCount, total));
        int percent = total <= 0 ? 0 : Math.round(called * 100f / total);
        ProgressFill.apply(holder.binding.todoProgressFill, holder.binding.todoProgressRest, percent);
        holder.binding.todoProgress.setText("已完成 " + called + " / " + total + " 通");
        holder.binding.todoHighIntent.setText("高意向 " + item.highIntentCount + " 位");

        holder.binding.getRoot().setOnClickListener(v -> {
            if (clickListener != null) {
                clickListener.onTaskClick(item);
            }
        });
        holder.binding.todoToggle.setOnClickListener(v -> {
            if (toggleListener != null) {
                toggleListener.onTaskToggle(item);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {

        final WbItemTodoTaskBinding binding;

        Holder(@NonNull WbItemTodoTaskBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
