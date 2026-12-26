package com.huixin.outbound.data.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.huixin.outbound.data.db.entity.CallbackReminderEntity;

import java.util.List;

@Dao
public interface CallbackDao {

    @Query("SELECT * FROM callback_reminders WHERE isDone = 0 ORDER BY remindAt ASC")
    LiveData<List<CallbackReminderEntity>> observePending();

    @Query("SELECT * FROM callback_reminders WHERE isDone = 0 ORDER BY remindAt ASC")
    List<CallbackReminderEntity> loadPending();

    @Query("SELECT * FROM callback_reminders WHERE id = :id LIMIT 1")
    CallbackReminderEntity loadById(long id);

    @Query("SELECT COUNT(*) FROM callback_reminders WHERE isDone = 0")
    LiveData<Integer> observePendingCount();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insert(CallbackReminderEntity entity);

    @Update
    void update(CallbackReminderEntity entity);

    @Delete
    void delete(CallbackReminderEntity entity);

    @Query("DELETE FROM callback_reminders WHERE id IN (:ids)")
    void deleteByIds(List<Long> ids);

    @Query("UPDATE callback_reminders SET isDone = 1 WHERE id = :id")
    void markDone(long id);

    @Query("UPDATE callback_reminders SET customerName = :name, phone = :phone WHERE customerId = :customerId")
    void syncCustomerInfo(long customerId, String name, String phone);
}
