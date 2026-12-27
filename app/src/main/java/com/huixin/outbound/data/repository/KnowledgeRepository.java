package com.huixin.outbound.data.repository;

import android.content.Context;

import androidx.lifecycle.LiveData;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.dao.AgentDao;
import com.huixin.outbound.data.db.dao.KnowledgeDao;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;
import com.huixin.outbound.util.AppExecutors;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 知识库聚合仓储：文档元信息 + 切片 + 本地关键词召回。
 */
public final class KnowledgeRepository {

    private static final String TAG = "KnowledgeRepo";
    private static final int WEIGHT_TEXT = 2;
    private static final int WEIGHT_KEYWORD = 3;
    private static final int WEIGHT_TITLE = 1;

    private static volatile KnowledgeRepository instance;

    private final AppDatabase db;
    private final KnowledgeDao knowledgeDao;

    private KnowledgeRepository(Context context) {
        this.db = AppDatabase.get(context.getApplicationContext());
        this.knowledgeDao = db.knowledgeDao();
    }

    public static KnowledgeRepository get(Context context) {
        if (instance == null) {
            synchronized (KnowledgeRepository.class) {
                if (instance == null) {
                    instance = new KnowledgeRepository(context);
                }
            }
        }
        return instance;
    }

    public LiveData<List<KnowledgeDocEntity>> observeAllDocs() {
        return knowledgeDao.observeAllDocs();
    }

    public void loadDocPage(String keyword, String category, int page, int pageSize,
                            RepositoryCallback<List<KnowledgeDocEntity>> cb) {
        final String kw = CustomerRepository.escapeLikeKeyword(keyword);
        final String cat = category == null ? "" : category.trim();
        final int size = pageSize <= 0 ? 20 : pageSize;
        final int index = page <= 0 ? 1 : page;
        Repositories.exec(() -> knowledgeDao.loadDocPage(kw, cat, size, (index - 1) * size), cb);
    }

    public void countDocPage(String keyword, String category, RepositoryCallback<Integer> cb) {
        final String kw = CustomerRepository.escapeLikeKeyword(keyword);
        final String cat = category == null ? "" : category.trim();
        Repositories.exec(() -> knowledgeDao.countDocPage(kw, cat), cb);
    }

    public void loadDoc(long docId, RepositoryCallback<KnowledgeDocEntity> cb) {
        Repositories.exec(() -> knowledgeDao.loadDocById(docId), cb);
    }

    /**
     * 保存文档并整体替换其切片：事务内写文档、删旧切片、写新切片并回填 chunkCount。
     *
     * @return 文档 id
     */
    public void saveDoc(KnowledgeDocEntity doc, List<KnowledgeChunkEntity> chunks, RepositoryCallback<Long> cb) {
        Repositories.exec(() -> {
            if (doc == null) {
                throw new IllegalArgumentException("知识库文档不能为空");
            }
            final List<KnowledgeChunkEntity> input = chunks == null ? new ArrayList<>() : chunks;
            final long[] docId = new long[1];
            db.runInTransaction(() -> {
                doc.updatedAt = TimeUtil.now();
                if (doc.id <= 0) {
                    doc.id = 0;
                    docId[0] = knowledgeDao.insertDoc(doc);
                } else {
                    knowledgeDao.updateDoc(doc);
                    docId[0] = doc.id;
                }
                doc.id = docId[0];
                knowledgeDao.deleteChunksByDoc(docId[0]);
                List<KnowledgeChunkEntity> batch = new ArrayList<>();
                for (int index = 0; index < input.size(); index++) {
                    KnowledgeChunkEntity source = input.get(index);
                    if (source == null) {
                        continue;
                    }
                    KnowledgeChunkEntity chunk = new KnowledgeChunkEntity();
                    chunk.id = 0;
                    chunk.docId = docId[0];
                    chunk.chunkIndex = index;
                    chunk.chunkText = source.chunkText == null ? "" : source.chunkText;
                    chunk.keywords = source.keywords == null ? "" : source.keywords;
                    chunk.embeddingBlob = source.embeddingBlob;
                    batch.add(chunk);
                }
                if (!batch.isEmpty()) {
                    knowledgeDao.insertChunks(batch);
                }
                doc.chunkCount = batch.size();
                knowledgeDao.updateDoc(doc);
            });
            return docId[0];
        }, cb);
    }

    public void deleteDoc(long docId, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> db.runInTransaction(() -> {
            knowledgeDao.deleteDocById(docId);
            String targetId = String.valueOf(docId);
            AgentDao agentDao = db.agentDao();
            List<AgentEntity> agents = agentDao.loadAll();
            if (agents == null) {
                return;
            }
            for (AgentEntity agent : agents) {
                if (agent == null || agent.kbIdsJson == null || agent.kbIdsJson.isEmpty()) {
                    continue;
                }
                List<String> ids = JsonUtil.toStringList(agent.kbIdsJson);
                boolean changed = false;
                for (int i = ids.size() - 1; i >= 0; i--) {
                    if (targetId.equals(ids.get(i).trim())) {
                        ids.remove(i);
                        changed = true;
                    }
                }
                if (changed) {
                    agent.kbIdsJson = JsonUtil.fromStringList(ids);
                    agentDao.update(agent);
                }
            }
        }), cb);
    }

    public void setEnabled(long docId, boolean enabled, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            KnowledgeDocEntity doc = knowledgeDao.loadDocById(docId);
            if (doc == null) {
                throw new IllegalStateException("知识库文档不存在: " + docId);
            }
            doc.enabled = enabled;
            knowledgeDao.updateDoc(doc);
        }, cb);
    }

    public void loadChunks(long docId, RepositoryCallback<List<KnowledgeChunkEntity>> cb) {
        Repositories.exec(() -> knowledgeDao.loadChunks(docId), cb);
    }

    /**
     * 本地关键词召回：对全部已启用切片打分，取分数最高的 topN 条并为其所属文档累加命中次数。
     */
    public void recall(String query, int topN, RepositoryCallback<List<KnowledgeChunkEntity>> cb) {
        recall(query, topN, null, true, cb);
    }

    /**
     * 本地关键词召回（限定文档范围）。
     *
     * @param docIds 允许召回的文档 id；传 null 表示全部已启用文档，传空列表表示不召回任何内容
     */
    public void recall(String query, int topN, List<Long> docIds,
                       RepositoryCallback<List<KnowledgeChunkEntity>> cb) {
        recall(query, topN, docIds, true, cb);
    }

    public static final class KnowledgeSnapshot {
        public final List<KnowledgeDocEntity> docs;
        public final List<KnowledgeChunkEntity> chunks;

        public KnowledgeSnapshot(List<KnowledgeDocEntity> docs, List<KnowledgeChunkEntity> chunks) {
            this.docs = docs == null ? Collections.emptyList() : docs;
            this.chunks = chunks == null ? Collections.emptyList() : chunks;
        }
    }

    /** 通话准备阶段同步加载绑定知识库快照到内存，消除通话中逐轮查库开销。 */
    public KnowledgeSnapshot loadSnapshotSync(List<Long> docIds) {
        if (docIds != null && docIds.isEmpty()) {
            return new KnowledgeSnapshot(Collections.emptyList(), Collections.emptyList());
        }
        List<KnowledgeDocEntity> docs = knowledgeDao.loadEnabledDocs();
        List<KnowledgeChunkEntity> chunks = docIds == null
                ? knowledgeDao.loadAllEnabledChunks()
                : Repositories.collectChunks(docIds, knowledgeDao::loadEnabledChunksInDocs);
        return new KnowledgeSnapshot(docs, chunks);
    }

    /**
     * 本地关键词召回（支持控制是否计入文档命中次数，避免分词多轮检索与手动测试虚增统计）。
     */
    public void recall(String query, int topN, List<Long> docIds, boolean countHits,
                       RepositoryCallback<List<KnowledgeChunkEntity>> cb) {
        Repositories.exec(() -> {
            List<KnowledgeChunkEntity> result = new ArrayList<>();
            if (query == null || query.trim().isEmpty() || topN <= 0) {
                return result;
            }
            if (docIds != null && docIds.isEmpty()) {
                return result;
            }
            List<String> tokens = buildTokens(query);
            if (tokens.isEmpty()) {
                return result;
            }
            List<KnowledgeDocEntity> docs = knowledgeDao.loadEnabledDocs();
            List<KnowledgeChunkEntity> chunks = docIds == null
                    ? knowledgeDao.loadAllEnabledChunks()
                    : Repositories.collectChunks(docIds, knowledgeDao::loadEnabledChunksInDocs);
            if (chunks == null || chunks.isEmpty()) {
                return result;
            }
            result.addAll(rankAndSelect(query, docs, chunks, topN, System.currentTimeMillis()));
            if (countHits) {
                Set<Long> hitDocIds = new HashSet<>();
                for (KnowledgeChunkEntity chunk : result) {
                    hitDocIds.add(chunk.docId);
                }
                for (Long docId : hitDocIds) {
                    knowledgeDao.increaseHit(docId);
                }
            }
            return result;
        }, cb);
    }

    /** 判断知识文档在指定时刻是否启用且未超过生效期/失效期。 */
    public static boolean isDocActiveAt(KnowledgeDocEntity doc, long nowMs) {
        if (doc == null || !doc.enabled) {
            return false;
        }
        if (doc.effectiveAt > 0L && nowMs < doc.effectiveAt) {
            return false;
        }
        return doc.expiresAt <= 0L || nowMs <= doc.expiresAt;
    }

    /** 解析语义版本号（如 v2 / 2.1 -> 2001）便于新旧版本排序比较。 */
    static long parseVersionRank(String versionTag) {
        if (versionTag == null) {
            return 0L;
        }
        String digits = versionTag.trim().toLowerCase(Locale.CHINA).replaceFirst("^v", "");
        if (digits.isEmpty()) {
            return 0L;
        }
        String[] parts = digits.split("\\.");
        long rank = 0L;
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            String num = parts[i].replaceAll("\\D+", "");
            long val = 0L;
            if (!num.isEmpty()) {
                try {
                    val = Long.parseLong(num.substring(0, Math.min(4, num.length())));
                } catch (NumberFormatException ignored) {
                    val = 0L;
                }
            }
            rank = rank * 1000L + Math.min(999L, val);
        }
        return rank;
    }

    /** 纯 Java 排序与过滤（支持直接运行 JVM 单元测试）：过滤失效/未生效文档、同相关度下优先新版，并附带来源元数据。 */
    public static List<KnowledgeChunkEntity> rankAndSelect(String query,
                                                           List<KnowledgeDocEntity> docs,
                                                           List<KnowledgeChunkEntity> candidateChunks,
                                                           int topN, long nowMs) {
        List<KnowledgeChunkEntity> result = new ArrayList<>();
        if (query == null || query.trim().isEmpty() || topN <= 0 || candidateChunks == null || candidateChunks.isEmpty()) {
            return result;
        }
        List<String> tokens = buildTokens(query);
        if (tokens.isEmpty()) {
            return result;
        }
        Map<Long, KnowledgeDocEntity> activeDocById = new HashMap<>();
        if (docs != null) {
            for (KnowledgeDocEntity doc : docs) {
                if (isDocActiveAt(doc, nowMs)) {
                    activeDocById.put(doc.id, doc);
                }
            }
        }
        long candidateNewestUpdatedAt = 0L;
        List<ScoredChunk> matchedRaw = new ArrayList<>();
        for (KnowledgeChunkEntity chunk : candidateChunks) {
            if (chunk == null) {
                continue;
            }
            KnowledgeDocEntity doc = activeDocById.get(chunk.docId);
            if (docs != null && doc == null) {
                continue;
            }
            String title = doc == null || doc.title == null ? "" : doc.title.toLowerCase(Locale.CHINA);
            int rawScore = score(chunk, title, tokens);
            if (rawScore > 0) {
                if (doc != null && doc.updatedAt > candidateNewestUpdatedAt) {
                    candidateNewestUpdatedAt = doc.updatedAt;
                }
                chunk.docTitle = doc == null || doc.title == null ? "" : doc.title;
                chunk.docVersion = doc == null || doc.versionTag == null ? "v1" : doc.versionTag;
                chunk.docUpdatedAt = doc == null ? 0L : doc.updatedAt;
                chunk.docSource = doc == null || doc.sourceUri == null ? "" : doc.sourceUri;
                matchedRaw.add(new ScoredChunk(chunk, rawScore, doc));
            }
        }
        List<ScoredChunk> scored = new ArrayList<>(matchedRaw.size());
        for (ScoredChunk item : matchedRaw) {
            int effectiveScore = item.score;
            if (item.doc != null && candidateNewestUpdatedAt > 0L && item.doc.updatedAt == candidateNewestUpdatedAt) {
                effectiveScore += 1;
            }
            scored.add(new ScoredChunk(item.chunk, effectiveScore, item.doc));
        }
        Collections.sort(scored, new Comparator<ScoredChunk>() {
            @Override
            public int compare(ScoredChunk left, ScoredChunk right) {
                if (left.score != right.score) {
                    return Integer.compare(right.score, left.score);
                }
                long leftUp = left.doc == null ? 0L : left.doc.updatedAt;
                long rightUp = right.doc == null ? 0L : right.doc.updatedAt;
                if (leftUp != rightUp) {
                    return Long.compare(rightUp, leftUp);
                }
                long leftVer = parseVersionRank(left.doc == null ? "" : left.doc.versionTag);
                long rightVer = parseVersionRank(right.doc == null ? "" : right.doc.versionTag);
                if (leftVer != rightVer) {
                    return Long.compare(rightVer, leftVer);
                }
                if (left.chunk.docId != right.chunk.docId) {
                    return Long.compare(left.chunk.docId, right.chunk.docId);
                }
                return Integer.compare(left.chunk.chunkIndex, right.chunk.chunkIndex);
            }
        });
        for (int index = 0; index < scored.size() && result.size() < topN; index++) {
            result.add(scored.get(index).chunk);
        }
        return result;
    }

    /** 检查单个切片是否直接命中了给定查询词。 */
    public static boolean chunkMatchesQuery(KnowledgeChunkEntity chunk, String query) {
        if (chunk == null || query == null || query.trim().isEmpty()) {
            return false;
        }
        List<String> tokens = buildTokens(query);
        if (tokens.isEmpty()) {
            return false;
        }
        String title = chunk.docTitle == null ? "" : chunk.docTitle.toLowerCase(Locale.CHINA);
        return score(chunk, title, tokens) > 0;
    }

    /** 严格直接命中判断：过滤纯疑问泛词 2-gram，避免“怎么/多少”单字误关无依据护栏。 */
    public static boolean chunkStrongMatchesQuery(KnowledgeChunkEntity chunk, String query) {
        if (chunk == null || query == null || query.trim().isEmpty()) {
            return false;
        }
        List<String> tokens = buildTokens(query);
        if (tokens.isEmpty()) {
            return false;
        }
        String text = chunk.chunkText == null ? "" : chunk.chunkText.toLowerCase(Locale.CHINA);
        String keywords = chunk.keywords == null ? "" : chunk.keywords.toLowerCase(Locale.CHINA);
        String title = chunk.docTitle == null ? "" : chunk.docTitle.toLowerCase(Locale.CHINA);
        int matchedSubstantiveGrams = 0;
        for (String token : tokens) {
            if (isGenericQuestionGram(token)) {
                continue;
            }
            boolean inChunk = text.contains(token) || keywords.contains(token) || title.contains(token);
            if (!inChunk) {
                continue;
            }
            if (token.length() >= 3) {
                return true;
            }
            matchedSubstantiveGrams++;
        }
        String compact = query.trim().replaceAll("[\\s，。？！、,.?!]+", "");
        int required = compact.length() <= 3 ? 1 : 2;
        return matchedSubstantiveGrams >= required;
    }

    private static boolean isGenericQuestionGram(String token) {
        return "怎么".equals(token) || "多少".equals(token) || "什么".equals(token)
                || "哪家".equals(token) || "可以".equals(token) || "你们".equals(token)
                || "我们".equals(token) || "请问".equals(token) || "这个".equals(token)
                || "那个".equals(token) || "是否".equals(token) || "一般".equals(token)
                || "到底".equals(token) || "究竟".equals(token) || "现在".equals(token)
                || "还是".equals(token) || "就是".equals(token);
    }

    /**
     * 文档命中次数加一（异步执行，无需回调）。
     */
    public void increaseHit(long docId) {
        AppExecutors.io().execute(() -> {
            try {
                knowledgeDao.increaseHit(docId);
            } catch (Throwable error) {
                Logger.w(TAG, "累加知识库命中次数失败", error);
            }
        });
    }

    private static int score(KnowledgeChunkEntity chunk, String title, List<String> tokens) {
        String text = chunk.chunkText == null ? "" : chunk.chunkText.toLowerCase(Locale.CHINA);
        String keywords = chunk.keywords == null ? "" : chunk.keywords.toLowerCase(Locale.CHINA);
        String docTitle = title == null ? "" : title;
        int score = 0;
        for (String token : tokens) {
            if (text.contains(token)) {
                score += WEIGHT_TEXT;
            }
            if (keywords.contains(token)) {
                score += WEIGHT_KEYWORD;
            }
            if (docTitle.contains(token)) {
                score += WEIGHT_TITLE;
            }
        }
        return score;
    }

    /**
     * 生成检索词：去标点后的完整片段 + 无标点 2-gram（过滤常见虚词缀，保留精确长词）。
     */
    public static List<String> buildTokens(String query) {
        Set<String> tokens = new LinkedHashSet<>();
        if (query == null) {
            return new ArrayList<>(tokens);
        }
        String cleaned = query.trim().toLowerCase(Locale.CHINA);
        if (cleaned.isEmpty()) {
            return new ArrayList<>(tokens);
        }
        String[] segments = cleaned.split("[\\s，。？！、；：“”‘’（）()\\[\\]【】《》,.?!;:\"'/]+");
        StringBuilder compact = new StringBuilder();
        for (String seg : segments) {
            if (seg.isEmpty()) {
                continue;
            }
            if (seg.length() >= 2) {
                tokens.add(seg);
            }
            compact.append(seg);
        }
        String dense = compact.toString();
        if (dense.length() == 1) {
            tokens.add(dense);
            return new ArrayList<>(tokens);
        }
        for (int index = 0; index + 1 < dense.length(); index++) {
            String gram = dense.substring(index, index + 2);
            if (!isStopEdge(gram.charAt(0)) || !isStopEdge(gram.charAt(1))) {
                tokens.add(gram);
            }
        }
        return new ArrayList<>(tokens);
    }

    private static boolean isStopEdge(char c) {
        return "的了呢吗啊吧呀哦嘛在是我你他她它这那和与及就也都很".indexOf(c) >= 0;
    }

    private static final class ScoredChunk {
        private final KnowledgeChunkEntity chunk;
        private final int score;
        private final KnowledgeDocEntity doc;

        private ScoredChunk(KnowledgeChunkEntity chunk, int score, KnowledgeDocEntity doc) {
            this.chunk = chunk;
            this.score = score;
            this.doc = doc;
        }
    }
}
