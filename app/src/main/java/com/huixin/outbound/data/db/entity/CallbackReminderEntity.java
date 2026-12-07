package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 工作台「预约回拨提醒条」数据源，可由 AI 意图自动写入。
 */
@Entity(
        tableName = "callback_reminders",
        indices = {@Index("remindAt")}
)
public class CallbackReminderEntity {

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

    @ColumnInfo(name = "remindAt")
    public long remindAt;

    @NonNull
    @ColumnInfo(name = "reason")
    public String reason = "";

    @ColumnInfo(name = "isDone")
    public boolean isDone;
}
