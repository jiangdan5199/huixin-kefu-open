package com.huixin.outbound.ui.kb;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * 知识库文档卡片列表：类型标签 + 标题 + 启用开关、正文预览、分类与命中统计、修改 / 删除。
 */
public final class KbDocAdapter extends RecyclerView.Adapter<KbDocAdapter.Holder> {

    /** 卡片交互回调。 */
    public interface Listener {
        void onPreview(KnowledgeDocEntity doc);

        void onEdit(KnowledgeDocEntity doc);

        void onDelete(KnowledgeDocEntity doc);

        void onToggle(KnowledgeDocEntity doc, boolean enabled);
    }

    private final List<KnowledgeDocEntity> items = new ArrayList<>();
    private final Listener listener;

    public KbDocAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submit(List<KnowledgeDocEntity> data) {
        items.clear();
        if (data != null) {
            items.addAll(data);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.kb_item_doc, parent, false);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        final KnowledgeDocEntity item = items.get(position);
        holder.type.setText(item.docType);
        holder.title.setText(item.title);
        holder.preview.setText(item.contentPreview);
        String category = item.category == null || item.category.isEmpty() ? "未分类" : item.category;
        String version = item.versionTag == null || item.versionTag.trim().isEmpty()
                ? "v1" : item.versionTag.trim();
        String expiryNote = formatExpiryBadge(item.expiresAt);
        holder.meta.setText(category + " · " + version
                + (expiryNote.isEmpty() ? "" : " · " + expiryNote)
                + " · 命中 " + item.hitCount + " 次");

        holder.enabled.setOnCheckedChangeListener(null);
        holder.enabled.setChecked(item.enabled);
        holder.enabled.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (listener != null) {
                listener.onToggle(item, isChecked);
            }
        });

        View.OnClickListener openPreview = v -> {
            if (listener != null) {
                listener.onPreview(item);
            }
        };
        holder.title.setOnClickListener(openPreview);
        holder.preview.setOnClickListener(openPreview);
        holder.editAction.setOnClickListener(v -> {
            if (listener != null) {
                listener.onEdit(item);
            }
        });
        holder.deleteAction.setOnClickListener(v -> {
            if (listener != null) {
                listener.onDelete(item);
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private static String formatExpiryBadge(long expiresAtMs) {
        if (expiresAtMs <= 0L) {
            return "";
        }
        if (System.currentTimeMillis() > expiresAtMs) {
            return "已过期";
        }
        String date = java.time.Instant.ofEpochMilli(expiresAtMs)
                .atZone(java.time.ZoneId.systemDefault())
                .toLocalDate()
                .toString();
        return "效期至 " + date;
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView type;
        final TextView title;
        final TextView preview;
        final TextView meta;
        final MaterialSwitch enabled;
        final TextView editAction;
        final TextView deleteAction;

        Holder(@NonNull View itemView) {
            super(itemView);
            type = itemView.findViewById(R.id.kbDocType);
            title = itemView.findViewById(R.id.kbDocTitle);
            preview = itemView.findViewById(R.id.kbDocPreview);
            meta = itemView.findViewById(R.id.kbDocMeta);
            enabled = itemView.findViewById(R.id.kbDocEnabled);
            editAction = itemView.findViewById(R.id.kbDocEditAction);
            deleteAction = itemView.findViewById(R.id.kbDocDeleteAction);
        }
    }
}
