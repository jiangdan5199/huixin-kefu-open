package com.huixin.outbound.data.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.huixin.outbound.data.db.entity.CallAttemptEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;

import java.util.List;

@Dao
public interface CallDao {

    // ---------------- 通话主记录 ----------------

    @Query("SELECT * FROM call_records ORDER BY updatedAt DESC")
    LiveData<List<CallRecordEntity>> observeAllRecords();

    @Query("SELECT * FROM call_records ORDER BY updatedAt DESC LIMIT :limit")
    List<CallRecordEntity> loadRecentRecords(int limit);

    @Query("SELECT * FROM call_records WHERE id = :id")
    CallRecordEntity loadRecordById(long id);

    @Query("SELECT * FROM call_records WHERE phone = :phone LIMIT 1")
    CallRecordEntity loadRecordByPhone(String phone);

    @Query("SELECT * FROM call_records WHERE id = :id")
    LiveData<CallRecordEntity> observeRecordById(long id);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertRecord(CallRecordEntity entity);

    @Update
    void updateRecord(CallRecordEntity entity);

    @Query("DELETE FROM call_records WHERE id = :id")
    void deleteRecord(long id);

    @Query("UPDATE call_records SET customerName = :name, phone = :newPhone WHERE phone = :oldPhone OR phone = :newPhone")
    void syncCustomerInfo(String oldPhone, String newPhone, String name);

    // ---------------- 多次呼叫明细 ----------------

    @Query("SELECT * FROM call_attempts WHERE recordId = :recordId ORDER BY seqNo ASC")
    List<CallAttemptEntity> loadAttempts(long recordId);

    @Query("SELECT * FROM call_attempts WHERE recordId = :recordId ORDER BY seqNo ASC")
    LiveData<List<CallAttemptEntity>> observeAttempts(long recordId);

    @Query("SELECT * FROM call_attempts WHERE id = :id")
    CallAttemptEntity loadAttemptById(long id);

    @Query("SELECT * FROM call_attempts WHERE recordId = :recordId ORDER BY seqNo DESC LIMIT 1")
    CallAttemptEntity loadLatestAttempt(long recordId);

    @Query("SELECT * FROM call_attempts WHERE status = 'CONNECTED' AND intentGrade = '' AND summary = '' "
            + "AND transcriptJson != '' AND transcriptJson != '[]' ORDER BY calledAt DESC LIMIT :limit")
    List<CallAttemptEntity> loadPendingAnalysisAttempts(int limit);

    @Query("SELECT COALESCE(MAX(seqNo), 0) FROM call_attempts WHERE recordId = :recordId")
    int maxSeqNo(long recordId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertAttempt(CallAttemptEntity entity);

    @Update
    void updateAttempt(CallAttemptEntity entity);

    @Query("DELETE FROM call_attempts WHERE id = :id")
    void deleteAttempt(long id);

    @Query("UPDATE call_attempts SET recordingPath = '' WHERE recordingPath = :path")
    void clearRecordingPath(String path);

    // ---------------- 统计 ----------------

    @Query("SELECT COUNT(*) FROM call_attempts WHERE calledAt >= :dayStart AND calledAt < :dayEnd")
    int countAttemptsInRange(long dayStart, long dayEnd);

    @Query("SELECT COUNT(*) FROM call_attempts WHERE calledAt >= :dayStart AND calledAt < :dayEnd AND status = 'CONNECTED'")
    int countConnectedInRange(long dayStart, long dayEnd);

    @Query("SELECT COUNT(DISTINCT recordId) FROM call_attempts WHERE calledAt >= :dayStart AND calledAt < :dayEnd AND (intentGrade = 'A' OR intentGrade = 'A类')")
    int countHighIntentInRange(long dayStart, long dayEnd);

    @Query("SELECT COALESCE(AVG(durationSec), 0.0) FROM call_attempts WHERE calledAt >= :dayStart AND calledAt < :dayEnd AND status = 'CONNECTED'")
    double avgDurationInRange(long dayStart, long dayEnd);

    @Query("SELECT intentGrade AS grade, COUNT(*) AS count FROM call_attempts "
            + "WHERE calledAt >= :dayStart AND calledAt < :dayEnd AND intentGrade != '' GROUP BY intentGrade")
    List<GradeCount> gradeDistribution(long dayStart, long dayEnd);

    /** 意向分布聚合结果。 */
    class GradeCount {
        public String grade;
        public int count;
    }
}
