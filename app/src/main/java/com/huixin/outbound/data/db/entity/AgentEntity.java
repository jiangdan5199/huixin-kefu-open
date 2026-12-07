package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * 智能体主表。
 */
@Entity(tableName = "agents")
public class AgentEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @NonNull
    @ColumnInfo(name = "name")
    public String name = "";

    @NonNull
    @ColumnInfo(name = "shortName")
    public String shortName = "";

    /** 本地裁剪头像 URI 或内置默认头像资源名 */
    @NonNull
    @ColumnInfo(name = "avatarUri")
    public String avatarUri = "";

    @NonNull
    @ColumnInfo(name = "scenario")
    public String scenario = "";

    @ColumnInfo(name = "enabled")
    public boolean enabled = true;

    @NonNull
    @ColumnInfo(name = "voiceId")
    public String voiceId = "";

    @NonNull
    @ColumnInfo(name = "dialect")
    public String dialect = "普通话";

    @NonNull
    @ColumnInfo(name = "bgAudio")
    public String bgAudio = "无背景音";

    @ColumnInfo(name = "bgVolume")
    public int bgVolume = 0;

    @NonNull
    @ColumnInfo(name = "customerRole")
    public String customerRole = "";

    @NonNull
    @ColumnInfo(name = "openingText")
    public String openingText = "";

    @NonNull
    @ColumnInfo(name = "systemPrompt")
    public String systemPrompt = "";

    /** 高 / 中 / 低 */
    @NonNull
    @ColumnInfo(name = "interruptLevel")
    public String interruptLevel = "中";

    /** 关联知识库 id 数组的 JSON */
    @NonNull
    @ColumnInfo(name = "kbIdsJson")
    public String kbIdsJson = "[]";

    /** 人工耳语预设话术数组的 JSON（空数组表示未配置） */
    @NonNull
    @ColumnInfo(name = "whisperPresetsJson")
    public String whisperPresetsJson = "[]";

    @ColumnInfo(name = "createdAt")
    public long createdAt;
}
