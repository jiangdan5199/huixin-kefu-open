package com.huixin.outbound.service.ai;

import android.content.Context;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentGlobalIntentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.JsonUtil;
import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * 异步加载通话所需的智能体、阶段与全局意图配置，避免三层嵌套回调堆积在编排器主类中。
 */
final class AgentBundleLoader {

    private static final String TAG = "StageOrchestrator";

    interface Callback {
        void onLoaded(AgentEntity agent, List<Long> kbDocIds,
                      List<AgentStageEntity> stages, List<AgentGlobalIntentEntity> intents);

        void onError(String message);
    }

    private AgentBundleLoader() {
    }

    static void load(Context context, long agentId, Callback callback) {
        AgentRepository repo = AgentRepository.get(context);
        repo.loadById(agentId, new RepositoryCallback<AgentEntity>() {
            @Override
            public void onSuccess(AgentEntity agent) {
                if (agent == null) {
                    callback.onError("智能体不存在，无法发起通话");
                    return;
                }
                List<Long> kbIds = parseKbIds(agent.kbIdsJson);
                if (kbIds.isEmpty()) {
                    Logger.w(TAG, "智能体未关联任何知识库文档，本通通话将不注入知识库内容");
                }
                loadStages(repo, agent, kbIds, callback);
            }

            @Override
            public void onError(Throwable error) {
                callback.onError("加载智能体失败：" + messageOf(error));
            }
        });
    }

    private static void loadStages(AgentRepository repo, AgentEntity agent, List<Long> kbIds, Callback callback) {
        repo.loadStages(agent.id, new RepositoryCallback<List<AgentStageEntity>>() {
            @Override
            public void onSuccess(List<AgentStageEntity> stageResult) {
                List<AgentStageEntity> stages = stageResult == null
                        ? new ArrayList<>() : new ArrayList<>(stageResult);
                repo.loadEnabledIntents(agent.id, new RepositoryCallback<List<AgentGlobalIntentEntity>>() {
                    @Override
                    public void onSuccess(List<AgentGlobalIntentEntity> intentResult) {
                        List<AgentGlobalIntentEntity> intents = intentResult == null
                                ? new ArrayList<>() : new ArrayList<>(intentResult);
                        callback.onLoaded(agent, kbIds, stages, intents);
                    }

                    @Override
                    public void onError(Throwable error) {
                        callback.onLoaded(agent, kbIds, stages, new ArrayList<>());
                    }
                });
            }

            @Override
            public void onError(Throwable error) {
                callback.onError("加载阶段配置失败：" + messageOf(error));
            }
        });
    }

    static List<Long> parseKbIds(String kbIdsJson) {
        List<Long> ids = new ArrayList<>();
        for (String raw : JsonUtil.toStringList(kbIdsJson)) {
            try {
                ids.add(Long.parseLong(raw.trim()));
            } catch (NumberFormatException ignored) {
                Logger.w(TAG, "忽略非法知识库 id: " + raw);
            }
        }
        return ids;
    }

    private static String messageOf(Throwable error) {
        return error == null || error.getMessage() == null ? "未知错误" : error.getMessage();
    }
}
