package com.huixin.outbound.ui.agents;

import android.content.Context;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.Logger;

import java.util.List;

/**
 * 新建智能体时的阶段 / 意图模板：从库内已有智能体克隆，避免在代码里硬编码业务话术。
 */
final class AgentFlowTemplate {

    private static final String TAG = "AgentFlowTemplate";

    interface OnTemplateReady {
        void onReady();
    }

    private AgentFlowTemplate() {
    }

    /** 取第一个已有智能体的阶段与意图作为模板写入草稿；库内无智能体时保持草稿为空。 */
    static void apply(Context context, AgentFlowDraft flow, OnTemplateReady callback) {
        AgentRepository.get(context).loadAll(new RepositoryCallback<List<AgentEntity>>() {
            @Override
            public void onSuccess(List<AgentEntity> agents) {
                AgentEntity template = null;
                if (agents != null) {
                    for (AgentEntity agent : agents) {
                        if (agent != null) {
                            template = agent;
                            break;
                        }
                    }
                }
                if (template == null) {
                    notifyReady(callback);
                    return;
                }
                loadStages(context, flow, template.id, callback);
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "读取模板智能体失败", error);
                notifyReady(callback);
            }
        });
    }

    private static void loadStages(Context context, AgentFlowDraft flow, long agentId,
                                   OnTemplateReady callback) {
        AgentRepository.get(context).loadStages(agentId,
                new RepositoryCallback<List<AgentStageEntity>>() {
                    @Override
                    public void onSuccess(List<AgentStageEntity> stages) {
                        loadIntents(context, flow, agentId, stages, callback);
                    }

                    @Override
                    public void onError(Throwable error) {
                        Logger.w(TAG, "读取模板阶段失败", error);
                        notifyReady(callback);
                    }
                });
    }

    private static void loadIntents(Context context, AgentFlowDraft flow, long agentId,
                                    List<AgentStageEntity> stages, OnTemplateReady callback) {
        AgentRepository.get(context).loadIntents(agentId,
                new RepositoryCallback<List<AgentGlobalIntentEntity>>() {
                    @Override
                    public void onSuccess(List<AgentGlobalIntentEntity> intents) {
                        flow.applyTemplate(stages, intents);
                        notifyReady(callback);
                    }

                    @Override
                    public void onError(Throwable error) {
                        Logger.w(TAG, "读取模板意图失败", error);
                        flow.applyTemplate(stages, null);
                        notifyReady(callback);
                    }
                });
    }

    private static void notifyReady(OnTemplateReady callback) {
        if (callback != null) {
            callback.onReady();
        }
    }
}
