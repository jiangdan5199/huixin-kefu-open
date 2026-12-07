package com.huixin.outbound.ui.workbench;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.databinding.WbItemRecentCallBinding;
import com.huixin.outbound.ui.agents.AgentAvatarLoader;
import com.huixin.outbound.util.PhoneUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台「最近通话」列表：智能体头像 + 客户名 + 意向标签 + 评分 + 呼 N 次徽章 + 纪要 + 脱敏号码 + 时间 + 时长。
 */
public class RecentCallAdapter extends RecyclerView.Adapter<RecentCallAdapter.Holder> {

    public interface OnRecordClickListener {
        void onRecordClick(CallRecordEntity record);
    }

    private static final String NO_SUMMARY = "暂无通话纪要";

    private final List<CallRecordEntity> items = new ArrayList<>();
    private final Map<Long, CallStatsQuery.RecordBrief> briefs = new HashMap<>();
    private final OnRecordClickListener listener;

    public RecentCallAdapter(OnRecordClickListener listener) {
        this.listener = listener;
    }

    public void submit(List<CallRecordEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    /** 补充最近一次已接通明细的纪要、时长与执行智能体头像。 */
    public void submitBriefs(Map<Long, CallStatsQuery.RecordBrief> data) {
        briefs.clear();
        if (data != null) {
            briefs.putAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        WbItemRecentCallBinding binding = WbItemRecentCallBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        CallRecordEntity item = items.get(position);
        CallStatsQuery.RecordBrief brief = briefs.get(item.id);

        holder.binding.recentName.setText(TextUtils.isEmpty(item.customerName) ? "未命名客户" : item.customerName);
        IntentGradeChip.apply(holder.binding.recentGrade, item.latestIntent);
        holder.binding.recentScore.setText(item.latestScore > 0 ? item.latestScore + "分" : "");
        holder.binding.recentScore.setVisibility(item.latestScore > 0 ? View.VISIBLE : View.GONE);
        if (item.attemptCount > 1) {
            holder.binding.recentAttempts.setVisibility(View.VISIBLE);
            holder.binding.recentAttempts.setText("呼" + item.attemptCount + "次");
        } else {
            holder.binding.recentAttempts.setVisibility(View.GONE);
        }

        String summary = brief == null ? "" : brief.summary;
        holder.binding.recentSummary.setText(TextUtils.isEmpty(summary) ? NO_SUMMARY : summary);
        holder.binding.recentPhone.setText(PhoneUtil.mask(item.phone));
        holder.binding.recentTime.setText(item.updatedAt > 0 ? TimeUtil.formatRelative(item.updatedAt) : "");

        if (brief != null && brief.durationSec > 0) {
            holder.binding.recentDuration.setVisibility(View.VISIBLE);
            holder.binding.recentDuration.setText(TimeUtil.formatDuration(brief.durationSec));
        } else {
            holder.binding.recentDuration.setVisibility(View.GONE);
        }
        AgentAvatarLoader.load(holder.binding.recentAvatar, brief == null ? "" : brief.agentAvatar);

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

        final WbItemRecentCallBinding binding;

        Holder(@NonNull WbItemRecentCallBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
