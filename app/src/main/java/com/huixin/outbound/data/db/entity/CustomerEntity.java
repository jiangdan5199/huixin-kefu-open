package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 客户表：phone 唯一索引防止重复导入。
 */
@Entity(
        tableName = "customers",
        indices = {@Index(value = "phone", unique = true)}
)
public class CustomerEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @NonNull
    @ColumnInfo(name = "name")
    public String name = "";

    @NonNull
    @ColumnInfo(name = "phone")
    public String phone = "";

    /** A / B / C / D */
    @NonNull
    @ColumnInfo(name = "intentGrade")
    public String intentGrade = "";

    @NonNull
    @ColumnInfo(name = "followStatus")
    public String followStatus = "";

    /** 全局禁止外呼标记（客户明确拒绝联系、错号或空号时置位）。 */
    @ColumnInfo(name = "doNotCall")
    public boolean doNotCall = false;

    /** 禁止外呼原因说明。 */
    @NonNull
    @ColumnInfo(name = "dncReason")
    public String dncReason = "";

    @NonNull
    @ColumnInfo(name = "tag")
    public String tag = "";

    /** 城市/预算/来源等自定义变量 JSON */
    @NonNull
    @ColumnInfo(name = "customVarsJson")
    public String customVarsJson = "{}";

    /** 跟进记录数组 JSON */
    @NonNull
    @ColumnInfo(name = "notesJson")
    public String notesJson = "[]";

    @ColumnInfo(name = "lastCallAt")
    public long lastCallAt;

    @ColumnInfo(name = "createdAt")
    public long createdAt;
}
