package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.data.repository.KnowledgeRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.AppExecutors;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 本地知识库检索：同义词扩展 + 版本有效期过滤 + 来源冲突提示，供通话中毫秒级注入 Prompt。
 */
public class LocalRagEngine {

    private static final int DEFAULT_TOP_N = 3;
    private static final int MAX_TOKENS = 6;
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final KnowledgeRepository repository;
    private final RagSynonymExpander synonymExpander;
    private final Object cacheLock = new Object();
    private List<Long> cachedDocIds;
    private List<KnowledgeDocEntity> cachedDocs;
    private List<KnowledgeChunkEntity> cachedChunks;
    private volatile boolean cacheWarmed;

    public LocalRagEngine(Context context) {
        this.repository = KnowledgeRepository.get(context);
        this.synonymExpander = RagSynonymExpander.fromContext(context);
    }

    /** 通话准备阶段异步预加载知识库到内存，通话中实现 0ms 同步召回。 */
    public void prewarm(List<Long> docIds) {
        final List<Long> snapshotIds = docIds == null ? null : new ArrayList<>(docIds);
        if (snapshotIds != null && snapshotIds.isEmpty()) {
            synchronized (cacheLock) {
                cachedDocIds = Collections.emptyList();
                cachedDocs = Collections.emptyList();
                cachedChunks = Collections.emptyList();
                cacheWarmed = true;
            }
            return;
        }
        AppExecutors.io().execute(() -> {
            try {
                KnowledgeRepository.KnowledgeSnapshot snap = repository.loadSnapshotSync(snapshotIds);
                synchronized (cacheLock) {
                    cachedDocIds = snapshotIds;
                    cachedDocs = snap.docs;
                    cachedChunks = snap.chunks;
                    cacheWarmed = true;
                }
            } catch (Throwable ignored) {
                // 回退到实时 DB 查询
            }
        });
    }

    /** 清理通话级内存知识快照，确保下一通能立即可见文档更新/禁用状态。 */
    public void clearCache() {
        synchronized (cacheLock) {
            cacheWarmed = false;
            cachedDocIds = null;
            cachedDocs = null;
            cachedChunks = null;
        }
    }

    private boolean matchesCachedDocIds(List<Long> a, List<Long> b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return a.equals(b);
    }

    /** 召回回调。 */
    public interface RecallCallback {
        void onResult(List<KnowledgeChunkEntity> chunks, String promptBlock);
    }

    public boolean isFactualPolicyQuestion(String query) {
        return synonymExpander.isFactualPolicyQuestion(query);
    }

    /** 判断召回切片是否直接命中了客户原始提问（排除仅靠阶段主题泛词带出的无关切片）。 */
    public boolean hasDirectMatchForUserQuestion(String rawUserText, String lastAiSentence,
                                                 List<KnowledgeChunkEntity> chunks) {
        if (chunks == null || chunks.isEmpty() || rawUserText == null || rawUserText.trim().isEmpty()) {
            return false;
        }
        String expandedUser = synonymExpander.expandQuery(rawUserText.trim(), lastAiSentence);
        for (KnowledgeChunkEntity chunk : chunks) {
            if (KnowledgeRepository.chunkStrongMatchesQuery(chunk, rawUserText)
                    || KnowledgeRepository.chunkStrongMatchesQuery(chunk, expandedUser)) {
                return true;
            }
        }
        return false;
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
        if (cacheWarmed) {
            List<KnowledgeDocEntity> docsSnap = null;
            List<KnowledgeChunkEntity> chunksSnap = null;
            boolean hitCache;
            synchronized (cacheLock) {
                hitCache = cacheWarmed && matchesCachedDocIds(docIds, cachedDocIds);
                if (hitCache) {
                    docsSnap = cachedDocs;
                    chunksSnap = cachedChunks;
                }
            }
            if (hitCache) {
                List<KnowledgeChunkEntity> hits = KnowledgeRepository.rankAndSelect(
                        effectiveQuery, docsSnap, chunksSnap, limit, System.currentTimeMillis());
                if (!hits.isEmpty()) {
                    java.util.Set<Long> hitDocIds = new java.util.LinkedHashSet<>();
                    for (KnowledgeChunkEntity h : hits) {
                        if (h != null && h.docId > 0L) {
                            hitDocIds.add(h.docId);
                        }
                    }
                    for (Long docId : hitDocIds) {
                        repository.increaseHit(docId);
                    }
                }
                deliver(callback, hits, factual);
                return;
            }
        }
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
        return formatForPrompt(chunks, factualQuestion, true);
    }

    public static String formatForPrompt(List<KnowledgeChunkEntity> chunks, boolean factualQuestion,
                                         boolean directQuestionMatched) {
        if (chunks == null || chunks.isEmpty()) {
            return factualQuestion
                    ? "【警告：未召回到任何相关知识条目！高风险事实禁区，严禁编造或猜测任何具体金额、百分比、折扣或承诺，只能告知记录后发文字明细核对】"
                    : "无（本轮未召回到知识库内容，严禁编造价格、比例与未提及的政策）";
        }
        StringBuilder builder = new StringBuilder();
        Set<Long> distinctDocs = new LinkedHashSet<>();
        for (int i = 0; i < chunks.size(); i++) {
            KnowledgeChunkEntity chunk = chunks.get(i);
            if (chunk.docId > 0L) {
                distinctDocs.add(chunk.docId);
            }
            builder.append("[").append(i + 1).append("]");
            String provenance = formatProvenance(chunk);
            if (!provenance.isEmpty()) {
                builder.append("（").append(provenance).append("）");
            } else {
                builder.append(' ');
            }
            builder.append(chunk.chunkText == null ? "" : chunk.chunkText.trim());
            if (i < chunks.size() - 1) {
                builder.append('\n');
            }
        }
        if (distinctDocs.size() >= 2) {
            builder.append("\n【多条来源一致性提示：若不同文档间的价格、折扣或政策存在冲突，严禁各取一半或混用；")
                    .append("必须仅采信版本更高、更新日期更近且在有效期内的条目，仍存疑时直说需记录核对】");
        }
        if (factualQuestion && !directQuestionMatched) {
            builder.append("\n【边界警示：客户当前追问的具体事实问题未在上方条目中找到直接依据，严禁挪用无关条目的数字替代回答，请告知记录核实后发文字明细！】");
        }
        return builder.toString();
    }

    private static String formatProvenance(KnowledgeChunkEntity chunk) {
        if (chunk == null) {
            return "";
        }
        StringBuilder meta = new StringBuilder();
        if (chunk.docTitle != null && !chunk.docTitle.trim().isEmpty()) {
            meta.append("来源：《").append(chunk.docTitle.trim()).append("》");
        }
        if (chunk.docVersion != null && !chunk.docVersion.trim().isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(chunk.docVersion.trim());
        }
        if (chunk.docUpdatedAt > 0L) {
            if (meta.length() > 0) meta.append(" · 更新 ");
            meta.append(Instant.ofEpochMilli(chunk.docUpdatedAt)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()
                    .format(DATE_FORMATTER));
        }
        return meta.toString();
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
