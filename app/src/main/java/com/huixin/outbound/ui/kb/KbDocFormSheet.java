package com.huixin.outbound.ui.kb;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.repository.KnowledgeRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.ui.common.ActionSheetPickerDialog;
import com.huixin.outbound.util.AppExecutors;

import java.util.List;

/**
 * 知识条目表单弹窗：新增手动 FAQ 与修改既有文档（标题、分类、问答内容）。
 */
public final class KbDocFormSheet {

    /** 保存成功回调。 */
    public interface OnSavedListener {
        void onSaved(long docId);
    }

    private KbDocFormSheet() {
    }

    /**
     * @param context  上下文
     * @param existing 传入 null 表示新增手动 FAQ，否则为修改
     * @param listener 保存成功回调
     */
    public static void show(Context context, KnowledgeDocEntity existing, OnSavedListener listener) {
        if (context == null) {
            return;
        }
        final boolean isNew = existing == null;
        final String[] categories = KbCategories.options(context);

        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        View content = LayoutInflater.from(context).inflate(R.layout.kb_sheet_doc_form, null, false);
        dialog.setContentView(content);
        dialog.expandOnShow();

        TextView headerView = content.findViewById(R.id.kbFormHeader);
        EditText titleInput = content.findViewById(R.id.kbFormTitle);
        TextView categoryView = content.findViewById(R.id.kbFormCategory);
        TextView typeView = content.findViewById(R.id.kbFormType);
        EditText contentInput = content.findViewById(R.id.kbFormContent);
        EditText versionInput = content.findViewById(R.id.kbFormVersion);
        EditText expiresInput = content.findViewById(R.id.kbFormExpires);
        TextView hintView = content.findViewById(R.id.kbFormHint);
        TextView saveButton = content.findViewById(R.id.kbFormSave);
        View cancelView = content.findViewById(R.id.kbFormCancel);
        View closeView = content.findViewById(R.id.kbFormClose);

        headerView.setText(isNew ? "添加知识库资料" : "修改知识条目");
        final String docType = isNew ? "FAQ" : existing.docType;
        typeView.setText(docType + (isNew ? "（手动录入）" : "（修改后重新切分切片）"));
        saveButton.setText(isNew ? "入库生效" : "保存修改");

        String currentCategory = isNew
                ? KbCategories.defaultCategory(context)
                : (TextUtils.isEmpty(existing.category) ? KbCategories.defaultCategory(context) : existing.category);
        categoryView.setText(currentCategory);
        categoryView.setOnClickListener(v -> ActionSheetPickerDialog.show(context, "选择所属分类",
                "分类用于知识库筛选与智能体话术检索",
                ActionSheetPickerDialog.optionsOf(categories),
                categoryView.getText().toString(),
                option -> categoryView.setText(option.value)));

        if (!isNew) {
            titleInput.setText(existing.title);
            versionInput.setText(TextUtils.isEmpty(existing.versionTag) ? "v1" : existing.versionTag);
            if (existing.expiresAt > 0L) {
                expiresInput.setText(java.time.Instant.ofEpochMilli(existing.expiresAt)
                        .atZone(java.time.ZoneId.systemDefault())
                        .toLocalDate()
                        .toString());
            }
            hintView.setText("正在载入原文…");
            KnowledgeRepository.get(context).loadChunks(existing.id,
                    new RepositoryCallback<List<KnowledgeChunkEntity>>() {
                        @Override
                        public void onSuccess(List<KnowledgeChunkEntity> chunks) {
                            if (contentInput.getText().length() == 0 && chunks != null && !chunks.isEmpty()) {
                                StringBuilder builder = new StringBuilder();
                                for (KnowledgeChunkEntity chunk : chunks) {
                                    if (builder.length() > 0) {
                                        builder.append("\n\n");
                                    }
                                    builder.append(chunk.chunkText);
                                }
                                contentInput.setText(builder.toString());
                            }
                            hintView.setText("已载入 " + (chunks == null ? 0 : chunks.size()) + " 个切片，保存后重新切分");
                        }

                        @Override
                        public void onError(Throwable error) {
                            hintView.setText("原文载入失败，可直接重新填写内容");
                        }
                    });
        } else {
            hintView.setText("Q/A 之间空一行可自动拆分为多个切片");
            versionInput.setText("v1");
        }

        cancelView.setOnClickListener(v -> dialog.dismiss());
        closeView.setOnClickListener(v -> dialog.dismiss());
        saveButton.setOnClickListener(v -> {
            final String title = titleInput.getText().toString().trim();
            final String body = contentInput.getText().toString().trim();
            final String category = categoryView.getText().toString();
            final String versionTag = versionInput.getText().toString().trim().isEmpty()
                    ? "v1" : versionInput.getText().toString().trim();
            final String expiresText = expiresInput.getText().toString().trim();
            long parsedExpiresAt = 0L;
            if (!expiresText.isEmpty()) {
                try {
                    parsedExpiresAt = java.time.LocalDate.parse(expiresText)
                            .plusDays(1)
                            .atStartOfDay(java.time.ZoneId.systemDefault())
                            .toInstant()
                            .toEpochMilli() - 1L;
                } catch (Exception e) {
                    hintView.setText("有效期格式请填写 YYYY-MM-DD，或留空长期有效");
                    return;
                }
            }
            if (title.isEmpty()) {
                hintView.setText("请填写知识标题");
                return;
            }
            if (body.isEmpty()) {
                hintView.setText("请填写问答内容或标准话术");
                return;
            }
            hintView.setText("正在切分并入库…");
            saveButton.setEnabled(false);
            saveDocument(context, existing, docType, title, category, versionTag, parsedExpiresAt,
                    body, dialog, hintView, saveButton, listener);
        });

        dialog.show();
    }

    private static void saveDocument(Context context, KnowledgeDocEntity existing, String docType,
                                     String title, String category, String versionTag, long expiresAt,
                                     String body, BottomSheetDialog dialog, TextView hintView,
                                     TextView saveButton, OnSavedListener listener) {
        AppExecutors.io().execute(() -> {
            try {
                List<String> pieces = "FAQ".equals(docType)
                        ? KbChunkFactory.splitFaq(body)
                        : KbChunkFactory.splitText(body);
                final List<KnowledgeChunkEntity> chunks = KbChunkFactory.build(pieces);
                if (chunks.isEmpty()) {
                    AppExecutors.runOnMain(() -> {
                        if (dialog.isShowing()) {
                            hintView.setText("未切分出有效内容，请检查正文");
                            saveButton.setEnabled(true);
                        }
                    });
                    return;
                }
                KnowledgeDocEntity target = new KnowledgeDocEntity();
                if (existing != null) {
                    target.id = existing.id;
                    target.sourceUri = existing.sourceUri;
                    target.hitCount = existing.hitCount;
                    target.enabled = existing.enabled;
                    target.effectiveAt = existing.effectiveAt;
                }
                target.title = title;
                target.category = category;
                target.docType = docType;
                target.versionTag = versionTag;
                target.expiresAt = expiresAt;
                target.contentPreview = KbChunkFactory.previewOf(body);

                KnowledgeRepository.get(context).saveDoc(target, chunks, new RepositoryCallback<Long>() {
                    @Override
                    public void onSuccess(Long docId) {
                        if (dialog.isShowing()) {
                            dialog.dismiss();
                        }
                        if (listener != null) {
                            listener.onSaved(docId == null ? target.id : docId);
                        }
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (!dialog.isShowing()) {
                            return;
                        }
                        hintView.setText("保存失败：" + (error == null || error.getMessage() == null
                                ? "未知错误" : error.getMessage()));
                        saveButton.setEnabled(true);
                    }
                });
            } catch (Throwable error) {
                AppExecutors.runOnMain(() -> {
                    if (!dialog.isShowing()) {
                        return;
                    }
                    hintView.setText("保存失败：" + (error.getMessage() == null ? "未知错误" : error.getMessage()));
                    saveButton.setEnabled(true);
                });
            }
        });
    }
}
