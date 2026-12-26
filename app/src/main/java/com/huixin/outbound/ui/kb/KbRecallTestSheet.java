package com.huixin.outbound.ui.kb;

import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.repository.KnowledgeRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 知识库召回测试弹窗：输入模拟客户提问，展示本地关键词召回的 Top 3 切片。
 */
public final class KbRecallTestSheet {

    private static final int TOP_N = 3;
    private static final int EXCERPT_BEFORE = 40;
    private static final int EXCERPT_LENGTH = 160;
    private static final String[] SAMPLE_QUERIES = {"合作费多少", "太贵了", "能开专票吗", "区域保护"};

    /** 召回完成回调（用于刷新文档命中次数）。 */
    public interface OnRecalledListener {
        void onRecalled();
    }

    private KbRecallTestSheet() {
    }

    public static void show(Context context, String initialQuery, OnRecalledListener listener) {
        if (context == null) {
            return;
        }
        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        View content = LayoutInflater.from(context).inflate(R.layout.kb_sheet_recall_test, null, false);
        dialog.setContentView(content);
        dialog.expandOnShow();

        EditText queryInput = content.findViewById(R.id.kbRecallQuery);
        TextView runButton = content.findViewById(R.id.kbRecallRun);
        TextView emptyView = content.findViewById(R.id.kbRecallEmpty);
        LinearLayout resultContainer = content.findViewById(R.id.kbRecallResults);
        LinearLayout sampleBar = content.findViewById(R.id.kbRecallSamples);
        View closeView = content.findViewById(R.id.kbRecallClose);

        emptyView.setText("输入问题后点击测试");
        if (initialQuery != null && !initialQuery.trim().isEmpty()) {
            queryInput.setText(initialQuery);
        }

        final List<Hit> hits = new ArrayList<>();
        final String[] queryHolder = new String[1];

        closeView.setOnClickListener(v -> dialog.dismiss());
        runButton.setOnClickListener(v -> {
            final String query = queryInput.getText().toString().trim();
            if (query.isEmpty()) {
                emptyView.setVisibility(View.VISIBLE);
                emptyView.setText("请输入测试问题");
                return;
            }
            // 收起软键盘，避免遮挡召回结果
            queryInput.clearFocus();
            InputMethodManager imm = (InputMethodManager) context.getSystemService(
                    Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(queryInput.getWindowToken(), 0);
            }
            queryHolder[0] = query;
            hits.clear();
            resultContainer.removeAllViews();
            emptyView.setVisibility(View.VISIBLE);
            emptyView.setText("检索中…");
            runButton.setEnabled(false);
            KnowledgeRepository.get(context).recall(query, TOP_N, null, false,
                    new RepositoryCallback<List<KnowledgeChunkEntity>>() {
                @Override
                public void onSuccess(List<KnowledgeChunkEntity> chunks) {
                    if (!dialog.isShowing()) {
                        return;
                    }
                    runButton.setEnabled(true);
                    if (chunks == null || chunks.isEmpty()) {
                        emptyView.setVisibility(View.VISIBLE);
                        emptyView.setText("未召回到相关内容");
                        if (listener != null) {
                            listener.onRecalled();
                        }
                        return;
                    }
                    emptyView.setVisibility(View.GONE);
                    boolean needsTitleLookup = false;
                    for (KnowledgeChunkEntity chunk : chunks) {
                        Hit hit = new Hit(chunk);
                        if (chunk.docTitle != null && !chunk.docTitle.trim().isEmpty()) {
                            String ver = chunk.docVersion == null || chunk.docVersion.trim().isEmpty()
                                    ? "" : "（" + chunk.docVersion.trim() + "）";
                            hit.docTitle = chunk.docTitle.trim() + ver;
                        } else {
                            needsTitleLookup = true;
                        }
                        hits.add(hit);
                    }
                    render(context, resultContainer, hits, queryHolder[0]);
                    if (needsTitleLookup) {
                        resolveTitles(context, dialog, resultContainer, hits, queryHolder[0]);
                    }
                    if (listener != null) {
                        listener.onRecalled();
                    }
                }

                @Override
                public void onError(Throwable error) {
                    if (!dialog.isShowing()) {
                        return;
                    }
                    runButton.setEnabled(true);
                    emptyView.setVisibility(View.VISIBLE);
                    emptyView.setText("召回失败：" + (error == null || error.getMessage() == null
                            ? "未知错误" : error.getMessage()));
                }
            });
        });
        queryInput.setOnEditorActionListener((v, actionId, event) -> {
            runButton.performClick();
            return true;
        });
        buildSampleBar(context, sampleBar, queryInput, runButton);

        dialog.show();
    }

    /** 高频测试词：点击即填入并立刻执行召回。 */
    private static void buildSampleBar(Context context, LinearLayout bar, EditText queryInput,
                                       TextView runButton) {
        if (bar == null) {
            return;
        }
        bar.removeAllViews();
        int padding = Math.round(context.getResources().getDisplayMetrics().density * 12);
        int marginEnd = Math.round(context.getResources().getDisplayMetrics().density * 8);
        for (String sample : SAMPLE_QUERIES) {
            TextView chip = new TextView(context);
            chip.setText(sample);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(Math.round(context.getResources().getDisplayMetrics().density * 44));
            chip.setPadding(padding, 0, padding, 0);
            chip.setBackgroundResource(R.drawable.bg_action_neutral);
            chip.setTextColor(ContextCompat.getColor(context, R.color.neutral_action_text));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMarginEnd(marginEnd);
            chip.setLayoutParams(params);
            chip.setOnClickListener(v -> {
                queryInput.setText(sample);
                runButton.performClick();
            });
            bar.addView(chip);
        }
    }

    private static void resolveTitles(Context context, BottomSheetDialog dialog,
                                      LinearLayout container, List<Hit> hits, String query) {
        Set<Long> pending = new LinkedHashSet<>();
        for (Hit hit : hits) {
            pending.add(hit.chunk.docId);
        }
        if (pending.isEmpty()) {
            return;
        }
        final List<Hit> snapshot = new ArrayList<>(hits);
        final int[] remaining = {pending.size()};
        for (Long docId : pending) {
            KnowledgeRepository.get(context).loadDoc(docId, new RepositoryCallback<KnowledgeDocEntity>() {
                @Override
                public void onSuccess(KnowledgeDocEntity doc) {
                    if (!dialog.isShowing()) {
                        return;
                    }
                    for (Hit hit : snapshot) {
                        if (hit.chunk.docId == docId) {
                            hit.docTitle = doc == null || doc.title == null || doc.title.isEmpty()
                                    ? "未知文档" : doc.title;
                        }
                    }
                    if (--remaining[0] == 0) {
                        render(context, container, snapshot, query);
                    }
                }

                @Override
                public void onError(Throwable error) {
                    if (!dialog.isShowing()) {
                        return;
                    }
                    for (Hit hit : snapshot) {
                        if (hit.chunk.docId == docId && hit.docTitle == null) {
                            hit.docTitle = "未知文档";
                        }
                    }
                    if (--remaining[0] == 0) {
                        render(context, container, snapshot, query);
                    }
                }
            });
        }
    }

    private static void render(Context context, LinearLayout container, List<Hit> hits, String query) {
        container.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(context);
        for (Hit hit : hits) {
            View row = inflater.inflate(R.layout.kb_item_recall_hit, container, false);
            TextView titleView = row.findViewById(R.id.kbHitTitle);
            TextView indexView = row.findViewById(R.id.kbHitIndex);
            TextView excerptView = row.findViewById(R.id.kbHitExcerpt);
            titleView.setText(hit.docTitle == null ? "文档 #" + hit.chunk.docId : hit.docTitle);
            indexView.setText("切片 #" + (hit.chunk.chunkIndex + 1));
            excerptView.setText(buildExcerpt(context, hit.chunk.chunkText, query));
            container.addView(row);
        }
    }

    /** 截取命中片段并高亮检索词。 */
    private static CharSequence buildExcerpt(Context context, String text, String query) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        List<String> tokens = tokensOf(query);
        String lower = text.toLowerCase(Locale.CHINA);
        int first = -1;
        for (String token : tokens) {
            int index = lower.indexOf(token);
            if (index >= 0 && (first < 0 || index < first)) {
                first = index;
            }
        }
        int start = first < 0 ? 0 : Math.max(0, first - EXCERPT_BEFORE);
        int end = Math.min(text.length(), start + EXCERPT_LENGTH);
        String prefix = start > 0 ? "…" : "";
        String suffix = end < text.length() ? "…" : "";
        String excerpt = prefix + text.substring(start, end) + suffix;

        SpannableString spannable = new SpannableString(excerpt);
        String lowerExcerpt = excerpt.toLowerCase(Locale.CHINA);
        int background = ContextCompat.getColor(context, R.color.brand_tint);
        int foreground = ContextCompat.getColor(context, R.color.brand_primary);
        for (String token : tokens) {
            int from = 0;
            while (from >= 0 && from + token.length() <= lowerExcerpt.length()) {
                int index = lowerExcerpt.indexOf(token, from);
                if (index < 0) {
                    break;
                }
                spannable.setSpan(new BackgroundColorSpan(background), index, index + token.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                spannable.setSpan(new ForegroundColorSpan(foreground), index, index + token.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                from = index + token.length();
            }
        }
        return spannable;
    }

    /** 检索词：整句 + 按标点切开的词组（长度至少 2，避免单字过度高亮）。 */
    private static List<String> tokensOf(String query) {
        Set<String> tokens = new LinkedHashSet<>();
        if (query == null) {
            return new ArrayList<>(tokens);
        }
        String whole = query.trim().toLowerCase(Locale.CHINA);
        if (!whole.isEmpty()) {
            tokens.add(whole);
        }
        for (String part : whole.split("[\\s，。？！,.?!、；;：:]+")) {
            if (part.length() >= 2) {
                tokens.add(part);
            }
        }
        return new ArrayList<>(tokens);
    }

    private static final class Hit {
        private final KnowledgeChunkEntity chunk;
        private String docTitle;

        private Hit(KnowledgeChunkEntity chunk) {
            this.chunk = chunk;
        }
    }
}
