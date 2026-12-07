package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 按号码聚合的通话主记录，驱动「呼 3 次」徽章与意向演变。
 */
@Entity(
        tableName = "call_records",
        indices = {@Index("phone"), @Index("customerId")}
)
public class CallRecordEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @ColumnInfo(name = "customerId")
    public long customerId;

    @NonNull
    @ColumnInfo(name = "customerName")
    public String customerName = "";

    @NonNull
    @ColumnInfo(name = "phone")
    public String phone = "";

    @ColumnInfo(name = "agentId")
    public long agentId;

    @NonNull
    @ColumnInfo(name = "latestIntent")
    public String latestIntent = "";

    @ColumnInfo(name = "latestScore")
    public int latestScore;

    @ColumnInfo(name = "attemptCount")
    public int attemptCount;

    @ColumnInfo(name = "connectedCount")
    public int connectedCount;

    /** 意向演变文本，如「未接通 → B类(72分) → A类(93分)」 */
    @NonNull
    @ColumnInfo(name = "intentEvolution")
    public String intentEvolution = "";

    @ColumnInfo(name = "updatedAt")
    public long updatedAt;
}
