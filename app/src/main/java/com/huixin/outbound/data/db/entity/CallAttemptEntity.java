package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 多次呼叫明细表：每次拨打独立保存双声道 WAV 路径、4 维意向分与带时间戳的转写。
 */
@Entity(
        tableName = "call_attempts",
        foreignKeys = @ForeignKey(
                entity = CallRecordEntity.class,
                parentColumns = "id",
                childColumns = "recordId",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {@Index("recordId")}
)
public class CallAttemptEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @ColumnInfo(name = "recordId")
    public long recordId;

    @ColumnInfo(name = "seqNo")
    public int seqNo;

    @ColumnInfo(name = "calledAt")
    public long calledAt;

    /** CONNECTED / MISSED */
    @NonNull
    @ColumnInfo(name = "status")
    public String status = STATUS_MISSED;

    @ColumnInfo(name = "durationSec")
    public int durationSec;

    @NonNull
    @ColumnInfo(name = "recordingPath")
    public String recordingPath = "";

    @NonNull
    @ColumnInfo(name = "intentGrade")
    public String intentGrade = "";

    @ColumnInfo(name = "intentScore")
    public int intentScore;

    @ColumnInfo(name = "scoreDelta")
    public int scoreDelta;

    @NonNull
    @ColumnInfo(name = "intentReason")
    public String intentReason = "";

    /** 4 维评分 JSON：[{"label":"需求明确度","score":96}, ...] */
    @NonNull
    @ColumnInfo(name = "dimsJson")
    public String dimsJson = "[]";

    /** 槽位 JSON：{"所在城市":"杭州", ...} */
    @NonNull
    @ColumnInfo(name = "slotsJson")
    public String slotsJson = "{}";

    /** 转写 JSON：[{"role":"ai|customer","text":"...","startMs":0,"marker":""}] */
    @NonNull
    @ColumnInfo(name = "transcriptJson")
    public String transcriptJson = "[]";

    @NonNull
    @ColumnInfo(name = "missReason")
    public String missReason = "";

    /** 通话纪要（60 字以内） */
    @NonNull
    @ColumnInfo(name = "summary")
    public String summary = "";

    /** 发起外呼时填写的人工备注 */
    @NonNull
    @ColumnInfo(name = "note")
    public String note = "";

    /** 本通客户有效打断 AI 次数 */
    @ColumnInfo(name = "bargeInCount")
    public int bargeInCount;

    /** 本通触发静默探测次数 */
    @ColumnInfo(name = "silenceProbeCount")
    public int silenceProbeCount;

    /** 静默探测后客户恢复开口次数 */
    @ColumnInfo(name = "silenceRecoveredCount")
    public int silenceRecoveredCount;

    /** 本通客户有效完整发言轮数 */
    @ColumnInfo(name = "customerTurnCount")
    public int customerTurnCount;

    /** 本通模型与语音估算费用（单位：毫元，即 0.001 元） */
    @ColumnInfo(name = "estimatedCostMilliYuan")
    public int estimatedCostMilliYuan;

    public static final String STATUS_CONNECTED = "CONNECTED";
    public static final String STATUS_MISSED = "MISSED";
}
