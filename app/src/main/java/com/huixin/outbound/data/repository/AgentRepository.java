package com.huixin.outbound.data.repository;

import android.content.Context;

import androidx.lifecycle.LiveData;

import com.huixin.outbound.data.db.AppDatabase;
import com.huixin.outbound.data.db.dao.AgentDao;
import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.util.TimeUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 智能体聚合仓储：智能体主表 + 主线阶段 + 全局意图。
 */
public final class AgentRepository {

    private static final String COPY_SUFFIX = "（副本）";

    private static volatile AgentRepository instance;

    private final AppDatabase db;
    private final AgentDao agentDao;

    private AgentRepository(Context context) {
        this.db = AppDatabase.get(context.getApplicationContext());
        this.agentDao = db.agentDao();
    }

    public static AgentRepository get(Context context) {
        if (instance == null) {
            synchronized (AgentRepository.class) {
                if (instance == null) {
                    instance = new AgentRepository(context);
                }
            }
        }
        return instance;
    }

    public LiveData<List<AgentEntity>> observeAll() {
        return agentDao.observeAll();
    }

    public void loadAll(RepositoryCallback<List<AgentEntity>> cb) {
        Repositories.exec(agentDao::loadAll, cb);
    }

    public void loadById(long id, RepositoryCallback<AgentEntity> cb) {
        Repositories.exec(() -> agentDao.loadById(id), cb);
    }

    /**
     * 保存智能体：id 为 0 时新增，否则更新；新增时写入 createdAt。
     */
    public void save(AgentEntity agent, RepositoryCallback<Long> cb) {
        Repositories.exec(() -> {
            if (agent == null) {
                throw new IllegalArgumentException("智能体不能为空");
            }
            long now = TimeUtil.now();
            if (agent.id <= 0) {
                agent.id = 0;
                agent.createdAt = now;
                return agentDao.insert(agent);
            }
            if (agent.createdAt <= 0) {
                agent.createdAt = now;
            }
            agentDao.update(agent);
            return agent.id;
        }, cb);
    }

    /**
     * 单事务原子保存智能体、阶段与全局意图：避免多步保存半途失败导致数据残缺，并自动换算跳转阶段 ID。
     */
    public void saveWithFlow(AgentEntity agent, List<AgentStageEntity> stages,
                             List<AgentGlobalIntentEntity> intents,
                             IdentityHashMap<AgentGlobalIntentEntity, AgentStageEntity> jumpTargets,
                             RepositoryCallback<Long> cb) {
        Repositories.exec(() -> {
            if (agent == null) {
                throw new IllegalArgumentException("智能体不能为空");
            }
            final List<AgentStageEntity> stageList = stages == null ? new ArrayList<>() : stages;
            final List<AgentGlobalIntentEntity> intentList = intents == null ? new ArrayList<>() : intents;
            final long[] savedId = new long[1];
            db.runInTransaction(() -> {
                long now = TimeUtil.now();
                if (agent.id <= 0) {
                    agent.id = 0;
                    agent.createdAt = now;
                    savedId[0] = agentDao.insert(agent);
                    agent.id = savedId[0];
                } else {
                    if (agent.createdAt <= 0) {
                        agent.createdAt = now;
                    }
                    agentDao.update(agent);
                    savedId[0] = agent.id;
                }
                long agentId = savedId[0];

                Set<Long> ownedStages = new HashSet<>();
                for (AgentStageEntity existing : agentDao.loadStages(agentId)) {
                    ownedStages.add(existing.id);
                }
                agentDao.deleteStagesByAgent(agentId);
                IdentityHashMap<AgentStageEntity, Long> stageIdByRef = new IdentityHashMap<>();
                for (int index = 0; index < stageList.size(); index++) {
                    AgentStageEntity source = stageList.get(index);
                    if (source == null) {
                        continue;
                    }
                    AgentStageEntity stage = copyStage(source);
                    if (stage.id > 0 && !ownedStages.contains(stage.id)) {
                        stage.id = 0;
                    }
                    stage.agentId = agentId;
                    stage.sortOrder = index;
                    long persistedStageId = agentDao.insertStage(stage);
                    source.id = persistedStageId;
                    source.agentId = agentId;
                    source.sortOrder = index;
                    stageIdByRef.put(source, persistedStageId);
                }

                Set<Long> ownedIntents = new HashSet<>();
                for (AgentGlobalIntentEntity existing : agentDao.loadIntents(agentId)) {
                    ownedIntents.add(existing.id);
                }
                agentDao.deleteIntentsByAgent(agentId);
                for (AgentGlobalIntentEntity source : intentList) {
                    if (source == null) {
                        continue;
                    }
                    AgentGlobalIntentEntity intent = copyIntent(source);
                    if (intent.id > 0 && !ownedIntents.contains(intent.id)) {
                        intent.id = 0;
                    }
                    intent.agentId = agentId;
                    if (AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(intent.actionType)) {
                        AgentStageEntity ref = jumpTargets == null ? null : jumpTargets.get(source);
                        Long targetId = ref == null ? null : stageIdByRef.get(ref);
                        intent.targetStageId = targetId == null ? 0L : targetId;
                    } else {
                        intent.targetStageId = 0L;
                    }
                    long persistedIntentId = agentDao.insertIntent(intent);
                    source.id = persistedIntentId;
                    source.agentId = agentId;
                    source.targetStageId = intent.targetStageId;
                }
            });
            return savedId[0];
        }, cb);
    }

    public void delete(long id, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> db.runInTransaction(() -> {
            if (db.taskDao().countRunningByAgent(id) > 0) {
                throw new IllegalStateException("该智能体正在执行运行中的外呼任务，请先暂停或更换任务智能体");
            }
            agentDao.deleteById(id);
        }), cb);
    }

    public void loadStages(long agentId, RepositoryCallback<List<AgentStageEntity>> cb) {
        Repositories.exec(() -> agentDao.loadStages(agentId), cb);
    }

    /**
     * 整体替换阶段列表：事务内先清空再按传入顺序重排 sortOrder（从 0 开始）。
     * 已属于该智能体的阶段保留原 id，避免全局意图的 targetStageId 失效。
     */
    public void saveStages(long agentId, List<AgentStageEntity> stages, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            final List<AgentStageEntity> input = stages == null ? new ArrayList<>() : stages;
            db.runInTransaction(() -> {
                Set<Long> owned = new HashSet<>();
                for (AgentStageEntity existing : agentDao.loadStages(agentId)) {
                    owned.add(existing.id);
                }
                agentDao.deleteStagesByAgent(agentId);
                for (int index = 0; index < input.size(); index++) {
                    AgentStageEntity source = input.get(index);
                    if (source == null) {
                        continue;
                    }
                    AgentStageEntity stage = copyStage(source);
                    if (stage.id > 0 && !owned.contains(stage.id)) {
                        stage.id = 0;
                    }
                    stage.agentId = agentId;
                    stage.sortOrder = index;
                    agentDao.insertStage(stage);
                }
            });
        }, cb);
    }

    public void loadIntents(long agentId, RepositoryCallback<List<AgentGlobalIntentEntity>> cb) {
        Repositories.exec(() -> agentDao.loadIntents(agentId), cb);
    }

    /**
     * 整体替换全局意图列表：事务内先清空再按传入顺序写入。
     */
    public void saveIntents(long agentId, List<AgentGlobalIntentEntity> intents, RepositoryCallback<Boolean> cb) {
        Repositories.run(() -> {
            final List<AgentGlobalIntentEntity> input = intents == null ? new ArrayList<>() : intents;
            db.runInTransaction(() -> {
                Set<Long> owned = new HashSet<>();
                for (AgentGlobalIntentEntity existing : agentDao.loadIntents(agentId)) {
                    owned.add(existing.id);
                }
                agentDao.deleteIntentsByAgent(agentId);
                for (AgentGlobalIntentEntity source : input) {
                    if (source == null) {
                        continue;
                    }
                    AgentGlobalIntentEntity intent = copyIntent(source);
                    if (intent.id > 0 && !owned.contains(intent.id)) {
                        intent.id = 0;
                    }
                    intent.agentId = agentId;
                    agentDao.insertIntent(intent);
                }
            });
        }, cb);
    }

    public void loadEnabledIntents(long agentId, RepositoryCallback<List<AgentGlobalIntentEntity>> cb) {
        Repositories.exec(() -> agentDao.loadEnabledIntents(agentId), cb);
    }

    /**
     * 复制智能体及其阶段与全局意图，名称追加「（副本）」，返回新智能体 id。
     */
    public void duplicate(long sourceId, RepositoryCallback<Long> cb) {
        Repositories.exec(() -> {
            AgentEntity source = agentDao.loadById(sourceId);
            if (source == null) {
                throw new IllegalStateException("待复制的智能体不存在: " + sourceId);
            }
            List<AgentStageEntity> stages = agentDao.loadStages(sourceId);
            List<AgentGlobalIntentEntity> intents = agentDao.loadIntents(sourceId);
            final long[] newId = new long[1];
            db.runInTransaction(() -> {
                AgentEntity copy = new AgentEntity();
                copy.name = source.name + COPY_SUFFIX;
                copy.shortName = source.shortName;
                copy.avatarUri = source.avatarUri;
                copy.scenario = source.scenario;
                copy.enabled = source.enabled;
                copy.voiceId = source.voiceId;
                copy.dialect = source.dialect;
                copy.bgAudio = source.bgAudio;
                copy.bgVolume = source.bgVolume;
                copy.customerRole = source.customerRole;
                copy.openingText = source.openingText;
                copy.systemPrompt = source.systemPrompt;
                copy.interruptLevel = source.interruptLevel;
                copy.kbIdsJson = source.kbIdsJson;
                copy.whisperPresetsJson = source.whisperPresetsJson;
                copy.createdAt = TimeUtil.now();
                long agentId = agentDao.insert(copy);
                newId[0] = agentId;

                Map<Long, Long> stageIdMap = new HashMap<>();
                for (int index = 0; index < stages.size(); index++) {
                    AgentStageEntity stage = copyStage(stages.get(index));
                    stage.id = 0;
                    stage.agentId = agentId;
                    stage.sortOrder = index;
                    stageIdMap.put(stages.get(index).id, agentDao.insertStage(stage));
                }
                for (AgentGlobalIntentEntity item : intents) {
                    AgentGlobalIntentEntity intent = copyIntent(item);
                    intent.id = 0;
                    intent.agentId = agentId;
                    if (AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(intent.actionType)) {
                        Long mapped = stageIdMap.get(item.targetStageId);
                        intent.targetStageId = mapped == null ? 0 : mapped;
                    } else {
                        intent.targetStageId = 0;
                    }
                    agentDao.insertIntent(intent);
                }
            });
            return newId[0];
        }, cb);
    }

    /**
     * 同步统计智能体数量：仅供种子数据与后台任务使用，禁止在主线程调用。
     */
    public int countSync() {
        return agentDao.count();
    }

    private static AgentStageEntity copyStage(AgentStageEntity source) {
        AgentStageEntity stage = new AgentStageEntity();
        stage.id = source.id;
        stage.agentId = source.agentId;
        stage.sortOrder = source.sortOrder;
        stage.stageName = source.stageName;
        stage.targetSlots = source.targetSlots;
        stage.advanceCondition = source.advanceCondition;
        stage.stagePrompt = source.stagePrompt;
        return stage;
    }

    private static AgentGlobalIntentEntity copyIntent(AgentGlobalIntentEntity source) {
        AgentGlobalIntentEntity intent = new AgentGlobalIntentEntity();
        intent.id = source.id;
        intent.agentId = source.agentId;
        intent.intentName = source.intentName;
        intent.triggerExamples = source.triggerExamples;
        intent.actionType = source.actionType;
        intent.targetStageId = source.targetStageId;
        intent.responsePrompt = source.responsePrompt;
        intent.enabled = source.enabled;
        return intent;
    }
}
