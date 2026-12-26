package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Ignore;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 文档切片表，供通话中毫秒级 RAG 检索。
 */
@Entity(
        tableName = "knowledge_chunks",
        foreignKeys = @ForeignKey(
                entity = KnowledgeDocEntity.class,
                parentColumns = "id",
                childColumns = "docId",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {@Index("docId")}
)
public class KnowledgeChunkEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @ColumnInfo(name = "docId")
    public long docId;

    @ColumnInfo(name = "chunkIndex")
    public int chunkIndex;

    @NonNull
    @ColumnInfo(name = "chunkText")
    public String chunkText = "";

    /** 关键词，空格分隔，用于本地快速匹配 */
    @NonNull
    @ColumnInfo(name = "keywords")
    public String keywords = "";

    /** 可选向量 blob（预留） */
    @ColumnInfo(name = "embeddingBlob", typeAffinity = ColumnInfo.BLOB)
    public byte[] embeddingBlob;

    /** 运行时召回附带的文档来源元数据（不入库）。 */
    @Ignore
    public transient String docTitle = "";

    @Ignore
    public transient String docVersion = "";

    @Ignore
    public transient long docUpdatedAt;

    @Ignore
    public transient String docSource = "";
}
