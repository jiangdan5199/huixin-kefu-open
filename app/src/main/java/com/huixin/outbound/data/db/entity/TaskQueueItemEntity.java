package com.huixin.outbound.data.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * 任务拨打队列：支持断点续呼、未接重排与单条移出。
 */
@Entity(
        tableName = "task_queue_items",
        foreignKeys = {
                @ForeignKey(
                        entity = OutboundTaskEntity.class,
                        parentColumns = "id",
                        childColumns = "taskId",
                        onDelete = ForeignKey.CASCADE
                ),
                @ForeignKey(
                        entity = CustomerEntity.class,
                        parentColumns = "id",
                        childColumns = "customerId",
                        onDelete = ForeignKey.CASCADE
                )
        },
        indices = {@Index("taskId"), @Index("customerId")}
)
public class TaskQueueItemEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @ColumnInfo(name = "taskId")
    public long taskId;

    @ColumnInfo(name = "customerId")
    public long customerId;

    /** PENDING / DIALING / CONNECTED / MISSED / SKIPPED */
    @NonNull
    @ColumnInfo(name = "callStatus")
    public String callStatus = STATUS_PENDING;

    @ColumnInfo(name = "retryCount")
    public int retryCount;

    @ColumnInfo(name = "nextRetryAt")
    public long nextRetryAt;

    @ColumnInfo(name = "sortOrder")
    public int sortOrder;

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_DIALING = "DIALING";
    public static final String STATUS_CONNECTED = "CONNECTED";
    public static final String STATUS_MISSED = "MISSED";
    public static final String STATUS_SKIPPED = "SKIPPED";
}
