package com.huixin.outbound.data.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.huixin.outbound.data.db.entity.OutboundTaskEntity;
import com.huixin.outbound.data.db.entity.TaskQueueItemEntity;

import java.util.List;

@Dao
public interface TaskDao {

    @Query("SELECT * FROM outbound_tasks ORDER BY createdAt DESC")
    LiveData<List<OutboundTaskEntity>> observeAll();

    @Query("SELECT * FROM outbound_tasks ORDER BY createdAt DESC")
    List<OutboundTaskEntity> loadAll();

    @Query("SELECT * FROM outbound_tasks WHERE id = :id")
    OutboundTaskEntity loadById(long id);

    @Query("SELECT * FROM outbound_tasks WHERE status = 'RUNNING' ORDER BY createdAt ASC")
    List<OutboundTaskEntity> loadRunning();

    @Query("UPDATE outbound_tasks SET status = 'PAUSED' WHERE status = 'RUNNING'")
    void pauseAllRunning();

    @Query("SELECT COUNT(*) FROM outbound_tasks WHERE status = 'RUNNING'")
    LiveData<Integer> observeRunningCount();

    @Query("SELECT COUNT(*) FROM outbound_tasks WHERE agentId = :agentId AND status = 'RUNNING'")
    int countRunningByAgent(long agentId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insert(OutboundTaskEntity entity);

    @Update
    void update(OutboundTaskEntity entity);

    @Delete
    void delete(OutboundTaskEntity entity);

    @Query("DELETE FROM outbound_tasks WHERE id = :id")
    void deleteById(long id);

    // ---------------- 拨打队列 ----------------

    @Query("SELECT * FROM task_queue_items WHERE taskId = :taskId ORDER BY sortOrder ASC")
    List<TaskQueueItemEntity> loadQueue(long taskId);

    @Query("SELECT * FROM task_queue_items WHERE taskId = :taskId ORDER BY sortOrder ASC")
    LiveData<List<TaskQueueItemEntity>> observeQueue(long taskId);

    @Query("SELECT * FROM task_queue_items WHERE taskId = :taskId AND callStatus = 'PENDING' "
            + "AND (nextRetryAt = 0 OR nextRetryAt <= :now) ORDER BY sortOrder ASC LIMIT 1")
    TaskQueueItemEntity loadNextPending(long taskId, long now);

    @Query("SELECT COUNT(*) FROM task_queue_items WHERE taskId = :taskId")
    int countQueue(long taskId);

    @Query("SELECT COUNT(*) FROM task_queue_items WHERE taskId = :taskId AND callStatus = 'PENDING'")
    int countPending(long taskId);

    @Query("SELECT COALESCE(MIN(nextRetryAt), 0) FROM task_queue_items "
            + "WHERE taskId = :taskId AND callStatus = 'PENDING' AND nextRetryAt > :now")
    long loadEarliestNextRetryAt(long taskId, long now);

    @Query("UPDATE task_queue_items SET callStatus = 'PENDING' WHERE callStatus = 'DIALING'")
    void resetStuckDialingItems();

    @Query("SELECT MAX(sortOrder) FROM task_queue_items WHERE taskId = :taskId")
    Integer maxSortOrder(long taskId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertQueueItem(TaskQueueItemEntity entity);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    List<Long> insertQueueItems(List<TaskQueueItemEntity> entities);

    @Update
    void updateQueueItem(TaskQueueItemEntity entity);

    @Query("DELETE FROM task_queue_items WHERE id = :id")
    void deleteQueueItem(long id);

    @Query("DELETE FROM task_queue_items WHERE taskId = :taskId")
    void clearQueue(long taskId);
}
