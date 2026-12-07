package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * 知识库文档元信息（支持 PDF / Word / CSV / TXT / MD / FAQ）。
 */
@Entity(tableName = "knowledge_docs")
public class KnowledgeDocEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @NonNull
    @ColumnInfo(name = "title")
    public String title = "";

    @NonNull
    @ColumnInfo(name = "category")
    public String category = "";

    /** PDF / WORD / CSV / TXT / MD / FAQ */
    @NonNull
    @ColumnInfo(name = "docType")
    public String docType = "FAQ";

    @NonNull
    @ColumnInfo(name = "sourceUri")
    public String sourceUri = "";

    @NonNull
    @ColumnInfo(name = "contentPreview")
    public String contentPreview = "";

    @ColumnInfo(name = "chunkCount")
    public int chunkCount;

    @ColumnInfo(name = "hitCount")
    public int hitCount;

    @ColumnInfo(name = "enabled")
    public boolean enabled = true;

    @ColumnInfo(name = "updatedAt")
    public long updatedAt;
}
