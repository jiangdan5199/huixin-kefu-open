package com.huixin.outbound.ui.dialer;

import android.content.Context;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.JsonUtil;

import java.util.List;

/**
 * 耳语弹窗启动器：读取当前通话智能体的预设话术（来自数据库）后展示弹窗。
 */
final class WhisperLauncher {

    private WhisperLauncher() {
    }

    /**
     * @param agentId 智能体 id；<=0 时直接展示无预设的输入弹窗
     */
    static void show(Context context, long agentId, WhisperInputDialog.OnWhisperListener listener) {
        if (context == null) {
            return;
        }
        if (agentId <= 0) {
            WhisperInputDialog.show(context, null, listener);
            return;
        }
        AgentRepository.get(context).loadById(agentId, new RepositoryCallback<AgentEntity>() {
            @Override
            public void onSuccess(AgentEntity agent) {
                List<String> presets = agent == null
                        ? null
                        : JsonUtil.toStringList(agent.whisperPresetsJson);
                WhisperInputDialog.show(context, presets, listener);
            }

            @Override
            public void onError(Throwable error) {
                WhisperInputDialog.show(context, null, listener);
            }
        });
    }
}
