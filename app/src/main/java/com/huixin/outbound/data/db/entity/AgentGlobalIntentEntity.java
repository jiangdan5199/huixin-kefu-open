package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 全局意图旁路路由表。
 * actionType 取值：RETURN_STAGE / JUMP_STAGE / CALLBACK_HANGUP / REJECT_HANGUP。
 */
@Entity(
        tableName = "agent_global_intents",
        foreignKeys = @ForeignKey(
                entity = AgentEntity.class,
                parentColumns = "id",
                childColumns = "agentId",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {@Index("agentId")}
)
public class AgentGlobalIntentEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @ColumnInfo(name = "agentId")
    public long agentId;

    @NonNull
    @ColumnInfo(name = "intentName")
    public String intentName = "";

    /** 触发示例，逗号或换行分隔，用于本地关键词初筛 */
    @NonNull
    @ColumnInfo(name = "triggerExamples")
    public String triggerExamples = "";

    @NonNull
    @ColumnInfo(name = "actionType")
    public String actionType = ACTION_RETURN_STAGE;

    /** JUMP_STAGE 时跳转的目标阶段 id */
    @ColumnInfo(name = "targetStageId")
    public long targetStageId;

    @NonNull
    @ColumnInfo(name = "responsePrompt")
    public String responsePrompt = "";

    @ColumnInfo(name = "enabled")
    public boolean enabled = true;

    public static final String ACTION_RETURN_STAGE = "RETURN_STAGE";
    public static final String ACTION_JUMP_STAGE = "JUMP_STAGE";
    public static final String ACTION_CALLBACK_HANGUP = "CALLBACK_HANGUP";
    public static final String ACTION_REJECT_HANGUP = "REJECT_HANGUP";
}
