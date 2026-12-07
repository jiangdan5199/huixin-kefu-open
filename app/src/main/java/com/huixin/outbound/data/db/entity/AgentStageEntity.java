package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 主线阶段分步提词表：1.开场 → 2.摸底 → 3.方案 → 4.收口。
 */
@Entity(
        tableName = "agent_stages",
        foreignKeys = @ForeignKey(
                entity = AgentEntity.class,
                parentColumns = "id",
                childColumns = "agentId",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {@Index("agentId")}
)
public class AgentStageEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @ColumnInfo(name = "agentId")
    public long agentId;

    @ColumnInfo(name = "sortOrder")
    public int sortOrder;

    @NonNull
    @ColumnInfo(name = "stageName")
    public String stageName = "";

    /** 本阶段需采集槽位，逗号分隔 */
    @NonNull
    @ColumnInfo(name = "targetSlots")
    public String targetSlots = "";

    @NonNull
    @ColumnInfo(name = "advanceCondition")
    public String advanceCondition = "";

    @NonNull
    @ColumnInfo(name = "stagePrompt")
    public String stagePrompt = "";
}
