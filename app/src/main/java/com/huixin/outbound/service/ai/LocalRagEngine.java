package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.repository.KnowledgeRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 本地知识库检索：同义词扩展 + 单次全库评分召回 Top-N 切片，供通话中毫秒级注入 Prompt。
 */
public class LocalRagEngine {

    private static final int DEFAULT_TOP_N = 3;
    private static final int MAX_TOKENS = 6;

    private final KnowledgeRepository repository;
    private final RagSynonymExpander synonymExpander;

    public LocalRagEngine(Context context) {
        this.repository = KnowledgeRepository.get(context);
        this.synonymExpander = RagSynonymExpander.fromContext(context);
    }

    /** 召回回调。 */
    public interface RecallCallback {
        void onResult(List<KnowledgeChunkEntity> chunks, String promptBlock);
    }

    public boolean isFactualPolicyQuestion(String query) {
        return synonymExpander.isFactualPolicyQuestion(query);
    }

    /**
     * 召回 Top-N 切片并生成可直接注入 System Prompt 的文本块（全部已启用文档）。
     */
    public void recall(String query, int topN, RecallCallback callback) {
        recall(query, topN, null, "", callback);
    }

    /**
     * 召回 Top-N 切片并生成可直接注入 System Prompt 的文本块。
     *
     * @param docIds 允许召回的文档 id；null 表示全部已启用文档，空列表表示不召回（智能体未关联知识库）
     */
    public void recall(String query, int topN, List<Long> docIds, RecallCallback callback) {
        recall(query, topN, docIds, "", callback);
    }

    /** 支持带入上一句 AI 发言进行同义词/追问上下文扩展召回。 */
    public void recall(String query, int topN, List<Long> docIds,
                       String lastAiSentence, RecallCallback callback) {
        String normalized = query == null ? "" : query.trim();
        boolean factual = synonymExpander.isFactualPolicyQuestion(normalized);
        if (normalized.isEmpty() || (docIds != null && docIds.isEmpty())) {
            deliver(callback, Collections.emptyList(), factual);
            return;
        }
        int limit = topN <= 0 ? DEFAULT_TOP_N : topN;
        String effectiveQuery = synonymExpander.expandQuery(normalized, lastAiSentence);
        repository.recall(effectiveQuery, limit, docIds, true, new RepositoryCallback<List<KnowledgeChunkEntity>>() {
            @Override
            public void onSuccess(List<KnowledgeChunkEntity> hits) {
                deliver(callback, hits == null ? Collections.emptyList() : hits, factual);
            }

            @Override
            public void onError(Throwable error) {
                deliver(callback, Collections.emptyList(), factual);
            }
        });
    }

    private void deliver(RecallCallback callback, List<KnowledgeChunkEntity> chunks, boolean factual) {
        if (callback != null) {
            callback.onResult(chunks, formatForPrompt(chunks, factual));
        }
    }

    /** 生成【知识库参考】文本块；无命中时返回明确防编造说明。 */
    public static String formatForPrompt(List<KnowledgeChunkEntity> chunks) {
        return formatForPrompt(chunks, false);
    }

    public static String formatForPrompt(List<KnowledgeChunkEntity> chunks, boolean factualQuestion) {
        if (chunks == null || chunks.isEmpty()) {
            return factualQuestion
                    ? "【警告：未召回到任何相关知识条目！高风险事实禁区，严禁编造或猜测任何具体金额、百分比、折扣或承诺，只能告知记录后发文字明细核对】"
                    : "无（本轮未召回到知识库内容，严禁编造价格、比例与未提及的政策）";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            KnowledgeChunkEntity chunk = chunks.get(i);
            builder.append("[").append(i + 1).append("] ");
            builder.append(chunk.chunkText == null ? "" : chunk.chunkText.trim());
            if (i < chunks.size() - 1) {
                builder.append('\n');
            }
        }
        return builder.toString();
    }

    /** 2-gram + 整句分词，去重并限制数量。 */
    static List<String> tokenize(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        String compact = text.replaceAll("[\\s，。！？、,.!?;:；：\"'“”‘’（）()]+", "");
        if (compact.length() >= 2) {
            for (int i = 0; i + 2 <= compact.length() && tokens.size() < MAX_TOKENS; i++) {
                tokens.add(compact.substring(i, i + 2));
            }
        }
        if (!compact.isEmpty()) {
            tokens.add(compact);
        }
        return new ArrayList<>(tokens);
    }
}
