package com.huixin.outbound.data.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;

import java.util.List;

@Dao
public interface AgentDao {

    @Query("SELECT * FROM agents ORDER BY createdAt DESC")
    LiveData<List<AgentEntity>> observeAll();

    @Query("SELECT * FROM agents ORDER BY createdAt DESC")
    List<AgentEntity> loadAll();

    @Query("SELECT * FROM agents WHERE id = :id")
    AgentEntity loadById(long id);

    @Query("SELECT * FROM agents WHERE id = :id")
    LiveData<AgentEntity> observeById(long id);

    @Query("SELECT COUNT(*) FROM agents")
    int count();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insert(AgentEntity entity);

    @Update
    void update(AgentEntity entity);

    @Delete
    void delete(AgentEntity entity);

    @Query("DELETE FROM agents WHERE id = :id")
    void deleteById(long id);

    // ---------------- 主线阶段 ----------------

    @Query("SELECT * FROM agent_stages WHERE agentId = :agentId ORDER BY sortOrder ASC")
    List<AgentStageEntity> loadStages(long agentId);

    @Query("SELECT * FROM agent_stages WHERE agentId = :agentId ORDER BY sortOrder ASC")
    LiveData<List<AgentStageEntity>> observeStages(long agentId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertStage(AgentStageEntity entity);

    @Update
    void updateStage(AgentStageEntity entity);

    @Query("DELETE FROM agent_stages WHERE id = :id")
    void deleteStageById(long id);

    @Query("DELETE FROM agent_stages WHERE agentId = :agentId")
    void deleteStagesByAgent(long agentId);

    // ---------------- 全局意图 ----------------

    @Query("SELECT * FROM agent_global_intents WHERE agentId = :agentId ORDER BY id ASC")
    List<AgentGlobalIntentEntity> loadIntents(long agentId);

    @Query("SELECT * FROM agent_global_intents WHERE agentId = :agentId AND enabled = 1 ORDER BY id ASC")
    List<AgentGlobalIntentEntity> loadEnabledIntents(long agentId);

    @Query("SELECT * FROM agent_global_intents WHERE agentId = :agentId ORDER BY id ASC")
    LiveData<List<AgentGlobalIntentEntity>> observeIntents(long agentId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insertIntent(AgentGlobalIntentEntity entity);

    @Update
    void updateIntent(AgentGlobalIntentEntity entity);

    @Query("DELETE FROM agent_global_intents WHERE id = :id")
    void deleteIntentById(long id);

    @Query("DELETE FROM agent_global_intents WHERE agentId = :agentId")
    void deleteIntentsByAgent(long agentId);
}
