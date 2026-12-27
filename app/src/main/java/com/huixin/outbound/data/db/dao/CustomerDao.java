package com.huixin.outbound.data.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.huixin.outbound.data.db.entity.CustomerEntity;

import java.util.List;

@Dao
public interface CustomerDao {

    @Query("SELECT * FROM customers ORDER BY createdAt DESC")
    LiveData<List<CustomerEntity>> observeAll();

    @Query("SELECT * FROM customers WHERE id = :id")
    CustomerEntity loadById(long id);

    @Query("SELECT * FROM customers WHERE id = :id")
    LiveData<CustomerEntity> observeById(long id);

    @Query("SELECT * FROM customers WHERE phone = :phone LIMIT 1")
    CustomerEntity loadByPhone(String phone);

    @Query("SELECT * FROM customers WHERE id IN (:ids)")
    List<CustomerEntity> loadByIds(List<Long> ids);

    /**
     * 分页查询：关键词匹配姓名/手机号/标签/跟进状态/自定义变量，意向等级可空。
     */
    @Query("SELECT * FROM customers WHERE "
            + "(:keyword = '' OR name LIKE '%' || :keyword || '%' ESCAPE '\\' OR phone LIKE '%' || :keyword || '%' ESCAPE '\\' "
            + "OR tag LIKE '%' || :keyword || '%' ESCAPE '\\' OR followStatus LIKE '%' || :keyword || '%' ESCAPE '\\' "
            + "OR customVarsJson LIKE '%' || :keyword || '%' ESCAPE '\\') "
            + "AND (:grade = '' OR intentGrade = :grade) "
            + "ORDER BY createdAt DESC LIMIT :limit OFFSET :offset")
    List<CustomerEntity> loadPage(String keyword, String grade, int limit, int offset);

    @Query("SELECT COUNT(*) FROM customers WHERE "
            + "(:keyword = '' OR name LIKE '%' || :keyword || '%' ESCAPE '\\' OR phone LIKE '%' || :keyword || '%' ESCAPE '\\' "
            + "OR tag LIKE '%' || :keyword || '%' ESCAPE '\\' OR followStatus LIKE '%' || :keyword || '%' ESCAPE '\\' "
            + "OR customVarsJson LIKE '%' || :keyword || '%' ESCAPE '\\') "
            + "AND (:grade = '' OR intentGrade = :grade)")
    int countPage(String keyword, String grade);

    @Query("SELECT COUNT(*) FROM customers")
    int count();

    @Query("SELECT COUNT(*) FROM customers WHERE intentGrade = 'A'")
    LiveData<Integer> observeHighIntentCount();

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insert(CustomerEntity entity);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    List<Long> insertAll(List<CustomerEntity> entities);

    @Update
    void update(CustomerEntity entity);

    @Delete
    void delete(CustomerEntity entity);

    @Query("DELETE FROM customers WHERE id IN (:ids)")
    void deleteByIds(List<Long> ids);

    @Query("UPDATE customers SET lastCallAt = :calledAt WHERE id = :customerId")
    void updateLastCallAt(long customerId, long calledAt);

    @Query("UPDATE customers SET intentGrade = :grade, lastCallAt = :calledAt WHERE id = :customerId")
    void updateIntentGradeAndLastCallAt(long customerId, String grade, long calledAt);

    @Query("UPDATE customers SET intentGrade = :grade, followStatus = :followStatus WHERE id = :customerId")
    void updateIntentGradeAndFollowStatus(long customerId, String grade, String followStatus);

    @Query("UPDATE customers SET intentGrade = :grade, followStatus = :followStatus, doNotCall = :doNotCall, dncReason = :dncReason WHERE id = :customerId")
    void updateIntentGradeAndDnc(long customerId, String grade, String followStatus,
                                 boolean doNotCall, String dncReason);
}
