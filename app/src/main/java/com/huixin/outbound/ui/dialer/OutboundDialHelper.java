package com.huixin.outbound.ui.dialer;

import android.content.Context;

import com.huixin.outbound.data.db.entity.AgentEntity;
import com.huixin.outbound.data.db.entity.AgentStageEntity;
import com.huixin.outbound.data.db.entity.CallRecordEntity;
import com.huixin.outbound.data.db.entity.CustomerEntity;
import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.CustomerRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.service.call.CallController;
import com.huixin.outbound.service.call.CustomerDncPolicy;
import com.huixin.outbound.service.call.DialPreflight;
import com.huixin.outbound.service.ai.BailianKeyVerifier;
import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PhoneUtil;

import java.util.List;

/**
 * 外呼发起统一入口：拨号前环境预检 → 选择链路 → 解析执行智能体 → 交给 {@link CallController} 落库并拨号。
 *
 * <p>链路选择由 {@link DialPreflight} 决定：HFP 已连接走 AI 模式（AT / HFP + 百炼全双工）；
 * HFP 未连接时手动拨号降级为系统直拨（本机 SIM，无 AI 与录音）。
 *
 * <p>智能体解析顺序：该号码最近一次通话使用的智能体（若仍启用）→ 第一个已启用的智能体。
 */
public final class OutboundDialHelper {

    public static final String MSG_NO_AGENT = "请先创建并启用智能体";
    public static final String MSG_CALL_ACTIVE = "当前已有通话进行中";
    public static final String MSG_INVALID_PHONE = "请输入有效的拨打号码";
    /** 系统直拨成功后的回执文案。 */
    public static final String MSG_SYSTEM_ONE_TAP = "已通过本机系统直拨拨出（无 AI 对话与录音）";
    public static final String MSG_SYSTEM_DIAL_PAD = "已打开系统拨号盘，点击呼叫即可（无 AI 对话与录音）";
    public static final String MSG_SYSTEM_FAILED = "无法发起系统直拨，请检查本机是否可通话";

    private static final String TAG = "OutboundDial";

    private OutboundDialHelper() {
    }

    /**
     * 发起一通手动拨打：HFP 就绪走 AI 模式，否则降级为系统直拨。
     *
     * @param customerId   客户 id，未选客户时传 0
     * @param customerName 客户名，未选客户时传空串
     * @param phone        号码（可含空格/短横线，内部归一化）
     */
    public static void dial(Context context, long customerId, String customerName, String phone,
                            CallController.DialResultCallback callback) {
        dial(context, customerId, customerName, phone, "", callback);
    }

    /** 自动指派智能体并拨号（可带本次外呼备注）。 */
    public static void dial(Context context, long customerId, String customerName, String phone,
                            String note, CallController.DialResultCallback callback) {
        dialInternal(context, 0L, customerId, customerName, phone, note, callback);
    }

    /**
     * 使用指定智能体发起一通手动拨打（拨号盘已手动切换智能体时使用）。
     *
     * @param agentId 智能体 id；非法或未启用时回退到自动指派策略
     */
    public static void dialWithAgent(Context context, long agentId, long customerId, String customerName,
                                     String phone, CallController.DialResultCallback callback) {
        dialWithAgent(context, agentId, customerId, customerName, phone, "", callback);
    }

    /** 指定智能体拨号（可带本次外呼备注）。 */
    public static void dialWithAgent(Context context, long agentId, long customerId, String customerName,
                                     String phone, String note, CallController.DialResultCallback callback) {
        dialInternal(context, agentId, customerId, customerName, phone, note, callback);
    }

    private static void dialInternal(Context context, long agentId, long customerId, String customerName,
                                     String phone, String note, CallController.DialResultCallback callback) {
        if (context == null) {
            return;
        }
        DialPreflight.Result preflight = DialPreflight.manual(context, phone);
        if (preflight.mode == DialPreflight.Mode.BLOCKED) {
            notifyResult(callback, false, preflight.message);
            return;
        }
        String normalizedPhone = PhoneUtil.normalize(phone);
        CustomerRepository.get(context).loadByIdOrPhone(customerId, normalizedPhone,
                new RepositoryCallback<CustomerEntity>() {
                    @Override
                    public void onSuccess(CustomerEntity existing) {
                        String dncReason = CustomerDncPolicy.blockReason(existing);
                        if (!dncReason.isEmpty()) {
                            notifyResult(callback, false, dncReason);
                            return;
                        }
                        long resolvedCustomerId = customerId > 0L
                                ? customerId : (existing != null ? existing.id : 0L);
                        String resolvedName = (customerName == null || customerName.trim().isEmpty())
                                ? (existing != null ? existing.name : "") : customerName;
                        proceedAfterDncCheck(context, agentId, resolvedCustomerId, resolvedName,
                                normalizedPhone, note, preflight, callback);
                    }

                    @Override
                    public void onError(Throwable error) {
                        proceedAfterDncCheck(context, agentId, customerId, customerName,
                                normalizedPhone, note, preflight, callback);
                    }
                });
    }

    private static void proceedAfterDncCheck(Context context, long agentId, long customerId,
                                             String customerName, String normalizedPhone, String note,
                                             DialPreflight.Result preflight,
                                             CallController.DialResultCallback callback) {
        if (preflight.mode == DialPreflight.Mode.SYSTEM) {
            // HFP 未连接：降级为系统直拨，不落通话档案（没有录音与转写，结果未知）
            int result = SystemDialHelper.placeCall(context, normalizedPhone);
            if (result == SystemDialHelper.FAILED) {
                notifyResult(callback, false, MSG_SYSTEM_FAILED);
                return;
            }
            Logger.i(TAG, "hfp not ready, fallback to system dial, mode="
                    + (result == SystemDialHelper.ONE_TAP ? "one-tap" : "dial-pad"));
            notifyResult(callback, true, result == SystemDialHelper.ONE_TAP
                    ? MSG_SYSTEM_ONE_TAP : MSG_SYSTEM_DIAL_PAD);
            return;
        }
        // AI 模式：拨号前真实校验一次百炼 Key（命中 30 分钟缓存则直接放行）
        BailianKeyVerifier.verify(context, result -> {
            if (!result.ok) {
                notifyResult(callback, false, "百炼 Key 校验失败：" + result.message
                        + "。请到「系统配置 → 阿里云百炼配置」检查后重试");
                return;
            }
            dialAi(context, agentId, customerId, customerName, normalizedPhone, note, callback);
        });
    }

    private static void dialAi(Context context, long agentId, long customerId, String customerName,
                               String phone, String note, CallController.DialResultCallback callback) {
        Context app = context.getApplicationContext();
        String normalized = PhoneUtil.normalize(phone);
        String name = customerName == null ? "" : customerName;
        if (agentId > 0) {
            dialWithSpecifiedAgent(app, agentId, customerId, name, normalized, note, callback);
            return;
        }
        CallRepository.get(app).loadRecordByPhone(normalized, new RepositoryCallback<CallRecordEntity>() {
            @Override
            public void onSuccess(CallRecordEntity record) {
                pickAgent(app, record == null ? 0L : record.agentId, customerId, name, normalized, note, callback);
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "读取号码历史智能体失败，改用默认智能体", error);
                pickAgent(app, 0L, customerId, name, normalized, note, callback);
            }
        });
    }

    private static void dialWithSpecifiedAgent(Context app, long agentId, long customerId, String customerName,
                                               String phone, String note,
                                               CallController.DialResultCallback callback) {
        AgentRepository.get(app).loadById(agentId, new RepositoryCallback<AgentEntity>() {
            @Override
            public void onSuccess(AgentEntity agent) {
                if (agent == null || !agent.enabled) {
                    Logger.w(TAG, "指定智能体不可用或已停用: " + agentId);
                    notifyResult(callback, false, "所选智能体已停用或不存在，请先启用或切换其他智能体");
                    return;
                }
                dialWithStages(app, agent, customerId, customerName, phone, note, callback);
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "读取指定智能体失败", error);
                notifyResult(callback, false, messageOf(error));
            }
        });
    }

    private static void pickAgent(Context app, long preferredAgentId, long customerId, String customerName,
                                  String phone, String note, CallController.DialResultCallback callback) {        AgentRepository.get(app).loadAll(new RepositoryCallback<List<AgentEntity>>() {
            @Override
            public void onSuccess(List<AgentEntity> agents) {
                AgentEntity chosen = null;
                if (agents != null) {
                    if (preferredAgentId > 0) {
                        for (AgentEntity agent : agents) {
                            if (agent != null && agent.id == preferredAgentId && agent.enabled) {
                                chosen = agent;
                                break;
                            }
                        }
                    }
                    if (chosen == null) {
                        for (AgentEntity agent : agents) {
                            if (agent != null && agent.enabled) {
                                chosen = agent;
                                break;
                            }
                        }
                    }
                }
                if (chosen == null) {
                    notifyResult(callback, false, MSG_NO_AGENT);
                    return;
                }
                dialWithStages(app, chosen, customerId, customerName, phone, note, callback);
            }

            @Override
            public void onError(Throwable error) {
                notifyResult(callback, false, messageOf(error));
            }
        });
    }

    private static void dialWithStages(Context app, AgentEntity agent, long customerId, String customerName,
                                       String phone, String note, CallController.DialResultCallback callback) {
        AgentRepository.get(app).loadStages(agent.id, new RepositoryCallback<List<AgentStageEntity>>() {
            @Override
            public void onSuccess(List<AgentStageEntity> stages) {
                int total = stages == null ? 0 : stages.size();
                CallController.get().dial(app, agent.id, customerId, customerName, phone, total, note, callback);
            }

            @Override
            public void onError(Throwable error) {
                Logger.w(TAG, "读取智能体阶段失败，按未知阶段数拨号", error);
                CallController.get().dial(app, agent.id, customerId, customerName, phone, 0, note, callback);
            }
        });
    }

    private static void notifyResult(CallController.DialResultCallback callback, boolean success, String message) {
        if (callback != null) {
            callback.onResult(success, message);
        }
    }

    private static String messageOf(Throwable error) {
        return error == null || error.getMessage() == null ? "拨号发起失败" : error.getMessage();
    }
}
