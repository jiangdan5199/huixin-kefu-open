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
        final String kw = keyword == null ? "" : keyword.trim();
        final String cat = category == null ? "" : category.trim();
        final int size = pageSize <= 0 ? 20 : pageSize;
        final int index = page <= 0 ? 1 : page;
        Repositories.exec(() -> knowledgeDao.loadDocPage(kw, cat, size, (index - 1) * size), cb);
    }

    public void countDocPage(String keyword, String category, RepositoryCallback<Integer> cb) {
        final String kw = keyword == null ? "" : keyword.trim();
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
            Map<Long, String> titleByDoc = new HashMap<>();
            List<KnowledgeDocEntity> docs = knowledgeDao.loadEnabledDocs();
            if (docs != null) {
                for (KnowledgeDocEntity doc : docs) {
                    titleByDoc.put(doc.id, doc.title == null ? "" : doc.title.toLowerCase(Locale.CHINA));
                }
            }
            List<KnowledgeChunkEntity> chunks = docIds == null
                    ? knowledgeDao.loadAllEnabledChunks()
                    : Repositories.collectChunks(docIds, knowledgeDao::loadEnabledChunksInDocs);
            if (chunks == null || chunks.isEmpty()) {
                return result;
            }
            List<ScoredChunk> scored = new ArrayList<>();
            for (KnowledgeChunkEntity chunk : chunks) {
                int score = score(chunk, titleByDoc.get(chunk.docId), tokens);
                if (score > 0) {
                    scored.add(new ScoredChunk(chunk, score));
                }
            }
            Collections.sort(scored, new Comparator<ScoredChunk>() {
                @Override
                public int compare(ScoredChunk left, ScoredChunk right) {
                    if (left.score != right.score) {
                        return Integer.compare(right.score, left.score);
                    }
                    if (left.chunk.docId != right.chunk.docId) {
                        return Long.compare(left.chunk.docId, right.chunk.docId);
                    }
                    return Integer.compare(left.chunk.chunkIndex, right.chunk.chunkIndex);
                }
            });
            Set<Long> hitDocIds = new HashSet<>();
            for (int index = 0; index < scored.size() && result.size() < topN; index++) {
                KnowledgeChunkEntity chunk = scored.get(index).chunk;
                result.add(chunk);
                hitDocIds.add(chunk.docId);
            }
            if (countHits) {
                for (Long docId : hitDocIds) {
                    knowledgeDao.increaseHit(docId);
                }
            }
            return result;
        }, cb);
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

        private ScoredChunk(KnowledgeChunkEntity chunk, int score) {
            this.chunk = chunk;
            this.score = score;
        }
    }
}
