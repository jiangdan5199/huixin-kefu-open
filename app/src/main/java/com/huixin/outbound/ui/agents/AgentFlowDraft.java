package com.huixin.outbound.ui.agents;

import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * 智能体表单的「阶段 + 全局意图」草稿状态：负责排序、删除、跳转目标引用与模板克隆。
 */
final class AgentFlowDraft {

    final List<AgentStageEntity> stages = new ArrayList<>();
    final List<AgentGlobalIntentEntity> intents = new ArrayList<>();
    /** 意图 → 跳转目标阶段实体（按引用保持，保存时再换算成新 id）。 */
    final IdentityHashMap<AgentGlobalIntentEntity, AgentStageEntity> jumpTargets =
            new IdentityHashMap<>();

    void clear() {
        stages.clear();
        intents.clear();
        jumpTargets.clear();
    }

    /** 按当前顺序重写 sortOrder。 */
    void renumber() {
        for (int index = 0; index < stages.size(); index++) {
            stages.get(index).sortOrder = index;
        }
    }

    void moveStage(int index, int delta) {
        int target = index + delta;
        if (index < 0 || index >= stages.size() || target < 0 || target >= stages.size()) {
            return;
        }
        stages.add(target, stages.remove(index));
        renumber();
    }

    boolean hasIntentReferencing(int stageIndex) {
        if (stageIndex < 0 || stageIndex >= stages.size()) {
            return false;
        }
        AgentStageEntity target = stages.get(stageIndex);
        for (AgentGlobalIntentEntity intent : intents) {
            if (AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(intent.actionType)
                    && jumpTargets.get(intent) == target) {
                return true;
            }
        }
        return false;
    }

    /** @return false 表示被拒绝（至少保留 1 个阶段） */
    boolean deleteStage(int index) {
        if (index < 0 || index >= stages.size()) {
            return false;
        }
        if (stages.size() <= 1) {
            return false;
        }
        AgentStageEntity removed = stages.remove(index);
        jumpTargets.entrySet().removeIf(entry -> {
            if (entry.getValue() == removed) {
                entry.getKey().targetStageId = 0L;
                return true;
            }
            return false;
        });
        renumber();
        return true;
    }

    void deleteIntent(int index) {
        if (index < 0 || index >= intents.size()) {
            return;
        }
        jumpTargets.remove(intents.remove(index));
    }

    int indexOfStage(AgentStageEntity target) {
        if (target == null) {
            return -1;
        }
        for (int index = 0; index < stages.size(); index++) {
            if (stages.get(index) == target) {
                return index;
            }
        }
        return -1;
    }

    /** 依据已落库的 targetStageId 重建「意图 → 阶段实体」引用。 */
    void rebuildJumpTargets() {
        jumpTargets.clear();
        for (AgentGlobalIntentEntity intent : intents) {
            if (!AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(intent.actionType)
                    || intent.targetStageId <= 0) {
                continue;
            }
            for (AgentStageEntity stage : stages) {
                if (stage.id == intent.targetStageId) {
                    jumpTargets.put(intent, stage);
                    break;
                }
            }
        }
    }

    /**
     * 用模板智能体的阶段与意图克隆出一份全新草稿（id 归零、JUMP_STAGE 目标按序号重连）。
     */
    void applyTemplate(List<AgentStageEntity> templateStages, List<AgentGlobalIntentEntity> templateIntents) {
        clear();
        if (templateStages == null || templateIntents == null) {
            return;
        }
        List<Long> sourceIds = new ArrayList<>();
        for (AgentStageEntity source : templateStages) {
            if (source == null) {
                continue;
            }
            AgentStageEntity copy = new AgentStageEntity();
            copy.stageName = source.stageName;
            copy.targetSlots = source.targetSlots;
            copy.advanceCondition = source.advanceCondition;
            copy.stagePrompt = source.stagePrompt;
            copy.sortOrder = stages.size();
            sourceIds.add(source.id);
            stages.add(copy);
        }
        for (AgentGlobalIntentEntity source : templateIntents) {
            if (source == null) {
                continue;
            }
            AgentGlobalIntentEntity copy = new AgentGlobalIntentEntity();
            copy.intentName = source.intentName;
            copy.triggerExamples = source.triggerExamples;
            copy.actionType = source.actionType;
            copy.responsePrompt = source.responsePrompt;
            copy.enabled = source.enabled;
            copy.targetStageId = 0L;
            intents.add(copy);
            if (AgentGlobalIntentEntity.ACTION_JUMP_STAGE.equals(source.actionType)) {
                int index = sourceIds.indexOf(source.targetStageId);
                if (index >= 0 && index < stages.size()) {
                    jumpTargets.put(copy, stages.get(index));
                }
            }
        }
    }
}
