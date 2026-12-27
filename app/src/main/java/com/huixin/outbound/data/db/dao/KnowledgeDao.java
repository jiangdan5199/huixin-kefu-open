package com.huixin.outbound.data.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.huixin.outbound.data.db.entity.KnowledgeChunkEntity;
import com.huixin.outbound.data.db.entity.KnowledgeDocEntity;

import java.util.List;

@Dao
public interface KnowledgeDao {

    @Query("SELECT * FROM knowledge_docs ORDER BY updatedAt DESC")
    LiveData<List<KnowledgeDocEntity>> observeAllDocs();

    @Query("SELECT * FROM knowledge_docs ORDER BY updatedAt DESC")
    List<KnowledgeDocEntity> loadAllDocs();

    @Query("SELECT * FROM knowledge_docs WHERE id = :id")
    KnowledgeDocEntity loadDocById(long id);

    @Query("SELECT * FROM knowledge_docs WHERE enabled = 1")
    List<KnowledgeDocEntity> loadEnabledDocs();

    @Query("SELECT * FROM knowledge_docs WHERE "
            + "(:keyword = '' OR title LIKE '%' || :keyword || '%' ESCAPE '\\' OR contentPreview LIKE '%' || :keyword || '%' ESCAPE '\\') "
            + "AND (:category = '' OR category = :category) "
            + "ORDER BY updatedAt DESC LIMIT :limit OFFSET :offset")
    List<KnowledgeDocEntity> loadDocPage(String keyword, String category, int limit, int offset);

    @Query("SELECT COUNT(*) FROM knowledge_docs WHERE "
            + "(:keyword = '' OR title LIKE '%' || :keyword || '%' ESCAPE '\\' OR contentPreview LIKE '%' || :keyword || '%' ESCAPE '\\') "
            + "AND (:category = '' OR category = :category)")
    int countDocPage(String keyword, String category);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertDoc(KnowledgeDocEntity entity);

    @Update
    void updateDoc(KnowledgeDocEntity entity);

    @Delete
    void deleteDoc(KnowledgeDocEntity entity);

    @Query("DELETE FROM knowledge_docs WHERE id = :id")
    void deleteDocById(long id);

    @Query("UPDATE knowledge_docs SET hitCount = hitCount + 1 WHERE id = :id")
    void increaseHit(long id);

    // ---------------- 切片 ----------------

    @Query("SELECT * FROM knowledge_chunks WHERE docId = :docId ORDER BY chunkIndex ASC")
    List<KnowledgeChunkEntity> loadChunks(long docId);

    /** 召回测试与通话中 RAG：仅检索已启用文档的切片。 */
    @Query("SELECT c.* FROM knowledge_chunks c "
            + "INNER JOIN knowledge_docs d ON d.id = c.docId "
            + "WHERE d.enabled = 1 AND (c.chunkText LIKE '%' || :keyword || '%' ESCAPE '\\' OR c.keywords LIKE '%' || :keyword || '%' ESCAPE '\\') "
            + "LIMIT :limit")
    List<KnowledgeChunkEntity> searchChunks(String keyword, int limit);

    @Query("SELECT c.* FROM knowledge_chunks c INNER JOIN knowledge_docs d ON d.id = c.docId WHERE d.enabled = 1")
    List<KnowledgeChunkEntity> loadAllEnabledChunks();

    /** 仅检索指定文档（智能体已关联知识库）范围内的已启用切片。 */
    @Query("SELECT c.* FROM knowledge_chunks c INNER JOIN knowledge_docs d ON d.id = c.docId "
            + "WHERE d.enabled = 1 AND c.docId IN (:docIds)")
    List<KnowledgeChunkEntity> loadEnabledChunksInDocs(List<Long> docIds);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    List<Long> insertChunks(List<KnowledgeChunkEntity> entities);

    @Query("DELETE FROM knowledge_chunks WHERE docId = :docId")
    void deleteChunksByDoc(long docId);
}
