package com.huixin.outbound.ui.kb;

import android.content.Context;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.KnowledgeRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 文档全文预览弹窗：正文预览 + 切片列表（最多展示前 50 个切片）。
 */
public final class KbDocPreviewSheet {

    private static final int MAX_VISIBLE_CHUNKS = 50;

    private KbDocPreviewSheet() {
    }

    public static void show(Context context, KnowledgeDocEntity doc) {
        if (context == null || doc == null) {
            return;
        }
        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        View content = LayoutInflater.from(context).inflate(R.layout.kb_sheet_doc_preview, null, false);
        dialog.setContentView(content);
        dialog.expandOnShow();

        TextView typeView = content.findViewById(R.id.kbPreviewType);
        TextView titleView = content.findViewById(R.id.kbPreviewTitle);
        TextView metaView = content.findViewById(R.id.kbPreviewMeta);
        TextView contentView = content.findViewById(R.id.kbPreviewContent);
        TextView agentLabel = content.findViewById(R.id.kbPreviewAgentLabel);
        LinearLayout agentList = content.findViewById(R.id.kbPreviewAgentList);
        TextView chunkLabel = content.findViewById(R.id.kbPreviewChunkLabel);
        TextView chunkMore = content.findViewById(R.id.kbPreviewChunkMore);
        LinearLayout chunkList = content.findViewById(R.id.kbPreviewChunkList);
        View closeView = content.findViewById(R.id.kbPreviewClose);

        typeView.setText(doc.docType);
        titleView.setText(doc.title);
        String ver = doc.versionTag == null || doc.versionTag.trim().isEmpty()
                ? "v1" : doc.versionTag.trim();
        String expiry = doc.expiresAt <= 0L
                ? "长期有效"
                : (System.currentTimeMillis() > doc.expiresAt
                        ? "已过期"
                        : "有效期至 " + java.time.Instant.ofEpochMilli(doc.expiresAt)
                                .atZone(java.time.ZoneId.systemDefault()).toLocalDate());
        metaView.setText("分类：" + (doc.category == null || doc.category.isEmpty() ? "未分类" : doc.category)
                + " · " + ver + " · " + expiry
                + " · 切片 " + doc.chunkCount
                + " · 命中 " + doc.hitCount + " 次"
                + " · 更新 " + TimeUtil.formatRelative(doc.updatedAt));
        contentView.setText(doc.contentPreview == null || doc.contentPreview.isEmpty()
                ? "（该文档没有可展示的正文预览）" : doc.contentPreview);
        chunkLabel.setText("切片列表（加载中…）");

        closeView.setOnClickListener(v -> dialog.dismiss());
        dialog.setOnShowListener(shown -> {
            FrameLayout sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet != null) {
                BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(sheet);
                behavior.setSkipCollapsed(true);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            }
        });
        dialog.show();

        KnowledgeRepository.get(context).loadChunks(doc.id, new RepositoryCallback<List<KnowledgeChunkEntity>>() {
            @Override
            public void onSuccess(List<KnowledgeChunkEntity> chunks) {
                if (!dialog.isShowing()) {
                    return;
                }
                renderChunks(context, chunkLabel, chunkList, chunkMore, chunks);
            }

            @Override
            public void onError(Throwable error) {
                if (!dialog.isShowing()) {
                    return;
                }
                chunkLabel.setText("切片列表读取失败：" + (error == null || error.getMessage() == null
                        ? "未知错误" : error.getMessage()));
            }
        });

        bindAgents(context, dialog, doc, agentLabel, agentList);
    }

    /** 展示已关联该文档的智能体。 */
    private static void bindAgents(Context context, BottomSheetDialog dialog, KnowledgeDocEntity doc,
                                   TextView label, LinearLayout container) {
        label.setText("已关联智能体（加载中…）");
        AgentRepository.get(context).loadAll(new RepositoryCallback<List<AgentEntity>>() {
            @Override
            public void onSuccess(List<AgentEntity> agents) {
                if (!dialog.isShowing()) {
                    return;
                }
                List<String> names = new ArrayList<>();
                if (agents != null) {
                    for (AgentEntity agent : agents) {
                        if (bindsDoc(agent.kbIdsJson, doc.id)) {
                            names.add(agent.shortName == null || agent.shortName.trim().isEmpty()
                                    ? agent.name : agent.shortName);
                        }
                    }
                }
                label.setText("已关联智能体（" + names.size() + "）");
                container.removeAllViews();
                if (names.isEmpty()) {
                    TextView empty = new TextView(context);
                    empty.setText("暂未绑定智能体");
                    empty.setTextAppearance(R.style.TextAppearance_HX_Caption);
                    container.addView(empty);
                    return;
                }
                for (String name : names) {
                    TextView chip = new TextView(context);
                    chip.setText(name);
                    chip.setTextAppearance(R.style.TextAppearance_HX_Caption);
                    chip.setTextColor(ContextCompat.getColor(context, R.color.brand_primary));
                    chip.setBackgroundResource(R.drawable.bg_chip_brand);
                    chip.setPadding(dp(context, 10), dp(context, 4), dp(context, 10), dp(context, 4));
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    params.setMarginEnd(dp(context, 6));
                    chip.setLayoutParams(params);
                    container.addView(chip);
                }
            }

            @Override
            public void onError(Throwable error) {
                if (dialog.isShowing()) {
                    label.setText("已关联智能体（读取失败）");
                }
            }
        });
    }

    private static boolean bindsDoc(String kbIdsJson, long docId) {
        for (String raw : JsonUtil.toStringList(kbIdsJson)) {
            try {
                if (Long.parseLong(raw.trim()) == docId) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
                // 非数字的历史数据直接跳过
            }
        }
        return false;
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    private static void renderChunks(Context context, TextView label, LinearLayout container,
                                     TextView moreView, List<KnowledgeChunkEntity> chunks) {
        container.removeAllViews();
        int total = chunks == null ? 0 : chunks.size();
        label.setText("切片列表（" + total + "）");
        if (total == 0) {
            moreView.setVisibility(View.VISIBLE);
            moreView.setText("该文档暂无切片，请重新上传或修改内容");
            return;
        }
        int visible = Math.min(total, MAX_VISIBLE_CHUNKS);
        LayoutInflater inflater = LayoutInflater.from(context);
        for (int index = 0; index < visible; index++) {
            KnowledgeChunkEntity chunk = chunks.get(index);
            View row = inflater.inflate(R.layout.kb_item_chunk, container, false);
            TextView indexView = row.findViewById(R.id.kbChunkIndex);
            TextView textView = row.findViewById(R.id.kbChunkText);
            indexView.setText("切片 #" + (chunk.chunkIndex + 1));
            textView.setText(chunk.chunkText);
            container.addView(row);
        }
        if (total > visible) {
            moreView.setVisibility(View.VISIBLE);
            moreView.setText("仅展示前 " + visible + " 个切片，共 " + total + " 个");
        } else {
            moreView.setVisibility(View.GONE);
        }
    }
}
