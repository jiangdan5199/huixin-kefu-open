package com.huixin.outbound.ui.workbench;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.databinding.WbItemTranscriptBubbleBinding;
import com.huixin.outbound.service.call.TranscriptLine;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 通话详情「对话转写」气泡列表：AI 靠右（品牌蓝底白字）、客户靠左（浅灰底深字），
 * 支持关键节点标记、敏感词告警与播放高亮。
 */
public class TranscriptAdapter extends RecyclerView.Adapter<TranscriptAdapter.Holder> {

    public interface OnLineClickListener {
        void onLineClick(int index, TranscriptLine line);
    }

    private static final int BUBBLE_RADIUS_DP = 14;
    private static final int RING_RADIUS_DP = 16;

    private final List<TranscriptLine> items = new ArrayList<>();
    private final OnLineClickListener listener;
    private final java.util.Set<Integer> expandedReasoningPositions = new java.util.HashSet<>();
    private int activeIndex = -1;

    public TranscriptAdapter(OnLineClickListener listener) {
        this.listener = listener;
    }

    public void submit(List<TranscriptLine> data) {
        items.clear();
        expandedReasoningPositions.clear();
        if (data != null) {
            items.addAll(data);
        }
        activeIndex = -1;
        notifyDataSetChanged();
    }

    /** 播放时高亮当前句；传 -1 取消高亮。 */
    public void setActiveIndex(int index) {
        if (index == activeIndex) {
            return;
        }
        int previous = activeIndex;
        activeIndex = index;
        if (previous >= 0 && previous < items.size()) {
            notifyItemChanged(previous);
        }
        if (index >= 0 && index < items.size()) {
            notifyItemChanged(index);
        }
    }

    public int getActiveIndex() {
        return activeIndex;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        WbItemTranscriptBubbleBinding binding = WbItemTranscriptBubbleBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        TranscriptLine line = items.get(position);
        boolean ai = line.isAi();
        boolean sensitive = MarkerLabels.isSensitive(line.marker);
        boolean active = position == activeIndex;
        float density = holder.itemView.getResources().getDisplayMetrics().density;

        holder.binding.bubbleRoot.setGravity(ai ? Gravity.END : Gravity.START);
        holder.binding.bubbleMeta.setGravity(ai ? Gravity.END : Gravity.START);
        holder.binding.bubbleText.setText(line.text);

        if (sensitive) {
            GradientDrawable background = new GradientDrawable();
            background.setCornerRadius(BUBBLE_RADIUS_DP * density);
            background.setColor(holder.itemView.getContext().getColor(R.color.semantic_danger_tint));
            background.setStroke(Math.round(density), holder.itemView.getContext().getColor(R.color.semantic_danger));
            holder.binding.bubbleText.setBackground(background);
            holder.binding.bubbleText.setTextColor(holder.itemView.getContext().getColor(R.color.semantic_danger));
        } else {
            holder.binding.bubbleText.setBackgroundResource(ai
                    ? R.drawable.bg_transcript_ai : R.drawable.bg_transcript_customer);
            holder.binding.bubbleText.setTextColor(holder.itemView.getContext().getColor(ai
                    ? R.color.ink_on_brand : R.color.ink_primary));
        }

        if (active) {
            GradientDrawable ring = new GradientDrawable();
            ring.setCornerRadius(RING_RADIUS_DP * density);
            ring.setColor(0x00000000);
            ring.setStroke(Math.round(2 * density), holder.itemView.getContext().getColor(R.color.semantic_orange));
            holder.binding.bubbleText.setForeground(ring);
        } else {
            holder.binding.bubbleText.setForeground(null);
        }

        String markerLabel = MarkerLabels.label(line.marker);
        if (markerLabel.isEmpty()) {
            holder.binding.bubbleMarker.setVisibility(View.GONE);
        } else {
            holder.binding.bubbleMarker.setVisibility(View.VISIBLE);
            holder.binding.bubbleMarker.setText(markerLabel);
            holder.binding.bubbleMarker.setBackgroundResource(MarkerLabels.backgroundRes(line.marker));
            holder.binding.bubbleMarker.setTextColor(holder.itemView.getContext().getColor(
                    MarkerLabels.colorRes(line.marker)));
        }

        String role = ai ? "AI 顾问" : (line.isCustomer() ? "客户" : "系统");
        holder.binding.bubbleRole.setText(active ? "▶ 播放中 · " + role : role);
        holder.binding.bubbleRole.setTextColor(holder.itemView.getContext().getColor(active
                ? R.color.semantic_orange : R.color.ink_muted));
        holder.binding.bubbleTime.setText(TimeUtil.formatDuration((int) (line.startMs / 1000L)));

        if (ai && line.hasReasoning()) {
            boolean expanded = expandedReasoningPositions.contains(position);
            holder.binding.bubbleReasonToggle.setVisibility(View.VISIBLE);
            holder.binding.bubbleReasonToggle.setText(expanded ? "推理 ▴" : "推理 ▾");
            holder.binding.bubbleReasoning.setVisibility(expanded ? View.VISIBLE : View.GONE);
            holder.binding.bubbleReasoning.setText(line.reasoning);
            holder.binding.bubbleReasonToggle.setOnClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) {
                    return;
                }
                if (expandedReasoningPositions.contains(pos)) {
                    expandedReasoningPositions.remove(pos);
                } else {
                    expandedReasoningPositions.add(pos);
                }
                notifyItemChanged(pos);
            });
        } else {
            holder.binding.bubbleReasonToggle.setVisibility(View.GONE);
            holder.binding.bubbleReasoning.setVisibility(View.GONE);
            holder.binding.bubbleReasonToggle.setOnClickListener(null);
        }

        holder.binding.getRoot().setOnClickListener(v -> {
            int index = holder.getBindingAdapterPosition();
            if (index == RecyclerView.NO_POSITION || listener == null) {
                return;
            }
            listener.onLineClick(index, items.get(index));
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {

        final WbItemTranscriptBubbleBinding binding;

        Holder(@NonNull WbItemTranscriptBubbleBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
