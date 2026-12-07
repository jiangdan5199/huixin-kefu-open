package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * 批量外呼任务主表（严格不含 SIP 线路字段）。
 */
@Entity(tableName = "outbound_tasks")
public class OutboundTaskEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @NonNull
    @ColumnInfo(name = "name")
    public String name = "";

    @ColumnInfo(name = "agentId")
    public long agentId;

    /** RUNNING / PAUSED / DONE */
    @NonNull
    @ColumnInfo(name = "status")
    public String status = STATUS_PAUSED;

    /** 拨打时段，如 "09:30-12:00,14:00-18:30" */
    @NonNull
    @ColumnInfo(name = "scheduleWindow")
    public String scheduleWindow = "";

    @ColumnInfo(name = "intervalMinSec")
    public int intervalMinSec = 15;

    @ColumnInfo(name = "intervalMaxSec")
    public int intervalMaxSec = 30;

    /** 未接重呼策略，如 "未接通 2 小时后重呼 1 次" */
    @NonNull
    @ColumnInfo(name = "retryPolicy")
    public String retryPolicy = "";

    @NonNull
    @ColumnInfo(name = "note")
    public String note = "";

    @ColumnInfo(name = "totalCount")
    public int totalCount;

    @ColumnInfo(name = "calledCount")
    public int calledCount;

    @ColumnInfo(name = "connectedCount")
    public int connectedCount;

    @ColumnInfo(name = "highIntentCount")
    public int highIntentCount;

    @ColumnInfo(name = "createdAt")
    public long createdAt;

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_PAUSED = "PAUSED";
    public static final String STATUS_DONE = "DONE";
}
