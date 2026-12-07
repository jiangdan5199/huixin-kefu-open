package com.huixin.outbound.ui.dialer;

import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.huixin.outbound.R;
import com.huixin.outbound.databinding.DialItemLiveBubbleBinding;
import com.huixin.outbound.service.call.TranscriptLine;
import com.huixin.outbound.ui.workbench.MarkerLabels;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 实况通话实时转写列表：AI 靠右（品牌蓝底白字）、客户靠左（浅灰底深字）。
 */
public class LiveTranscriptAdapter extends RecyclerView.Adapter<LiveTranscriptAdapter.Holder> {

    private final List<TranscriptLine> items = new ArrayList<>();

    public void submit(List<TranscriptLine> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    public int size() {
        return items.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        DialItemLiveBubbleBinding binding = DialItemLiveBubbleBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new Holder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        TranscriptLine line = items.get(position);
        boolean ai = line.isAi();
        holder.binding.liveBubbleRoot.setGravity(ai ? Gravity.END : Gravity.START);
        holder.binding.liveBubbleText.setText(line.text);
        holder.binding.liveBubbleText.setBackgroundResource(ai
                ? R.drawable.bg_transcript_ai : R.drawable.bg_transcript_customer);
        holder.binding.liveBubbleText.setTextColor(holder.itemView.getContext().getColor(ai
                ? R.color.ink_on_brand : R.color.ink_primary));

        String role = ai ? "AI" : (line.isCustomer() ? "客户" : "系统");
        String marker = MarkerLabels.label(line.marker);
        String meta = role + " · " + TimeUtil.formatDuration((int) (line.startMs / 1000L));
        if (!marker.isEmpty()) {
            meta = meta + " · " + marker;
        }
        holder.binding.liveBubbleMeta.setText(meta);
        holder.binding.liveBubbleMeta.setGravity(ai ? Gravity.END : Gravity.START);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {

        final DialItemLiveBubbleBinding binding;

        Holder(@NonNull DialItemLiveBubbleBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
