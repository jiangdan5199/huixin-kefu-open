package com.huixin.outbound.service.call;

import android.content.Context;

import com.huixin.outbound.data.repository.AgentRepository;
import com.huixin.outbound.data.repository.CallRepository;
import com.huixin.outbound.data.repository.RepositoryCallback;
import com.huixin.outbound.util.Logger;

/**
 * 通话控制门面：UI 唯一入口。
 *
 * <p>内部把「建档（call_records / call_attempts）」与「硬件拨号（HFP）」解耦：
 * 通话档案由 {@link CallRepository} 立即落库，硬件链路由 {@link HfpCallLink} 驱动。
 */
public final class CallController {

    private static final String TAG = "CallController";

    private static volatile CallController instance;

    /** 硬件链路实现（USB + HFP），由硬件层注入。 */
    public interface HfpCallLink {
        boolean isReady();

        default boolean isPeerPhoneBusy() {
            return false;
        }

        void dial(String phone, DialResultCallback callback);

        void hangup();

        default String hangupChecked() {
            hangup();
            return null;
        }

        void setMuted(boolean muted);

        void setHumanTakeover(boolean takeover);

        void sendWhisper(String text);
    }

    public interface DialResultCallback {
        void onResult(boolean success, String message);
    }

    private volatile HfpCallLink hfpCallLink;
    private volatile long hangupWaitUntilMs;
    private final java.util.concurrent.atomic.AtomicBoolean dialInFlight = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final android.os.Handler hangupHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    private CallController() {
    }

    public static CallController get() {
        if (instance == null) {
            synchronized (CallController.class) {
                if (instance == null) {
                    instance = new CallController();
                }
            }
        }
        return instance;
    }

    public void attachHfpLink(HfpCallLink link) {
        this.hfpCallLink = link;
    }

    public boolean isHfpReady() {
        HfpCallLink link = hfpCallLink;
        return link != null && link.isReady();
    }

    public boolean isPeerPhoneBusy() {
        HfpCallLink link = hfpCallLink;
        return link != null && link.isPeerPhoneBusy();
    }

    /** 上一通挂断请求是否仍在等待底层 AT+CHUP / IDLE 回执确认（防 300ms 立即连环撞呼）。 */
    public boolean isHangupClearing() {
        return System.currentTimeMillis() < hangupWaitUntilMs;
    }

    public void clearHangupWait() {
        hangupWaitUntilMs = 0L;
    }

    /**
     * 发起一通外呼：先落库通话档案，再驱动硬件拨号。
     */
    public void dial(Context context, long agentId, long customerId, String customerName, String phone,
                     int stageTotal, DialResultCallback callback) {
        dial(context, agentId, customerId, customerName, phone, stageTotal, "", callback);
    }

    /** 发起一通外呼（可带人工备注）。 */
    public void dial(Context context, long agentId, long customerId, String customerName, String phone,
                     int stageTotal, String note, DialResultCallback callback) {
        String sanitizedPhone = sanitizePhoneNumber(phone);
        if (sanitizedPhone.isEmpty()) {
            notifyResult(callback, false, "拨号号码无效");
            return;
        }
        if (CallSession.get().current().isActive()) {
            notifyResult(callback, false, "当前已有通话进行中");
            return;
        }
        if (!isHfpReady()) {
            notifyResult(callback, false, "HFP 未连接，请先在系统配置中绑定目标手机");
            return;
        }
        if (isPeerPhoneBusy() || isHangupClearing()) {
            notifyResult(callback, false, "目标手机正在通话、响铃或释放上一通线路，请稍候再拨");
            return;
        }
        if (!com.huixin.outbound.service.ai.BailianConfig
                .from(com.huixin.outbound.data.prefs.SecurePrefsManager.get(context)).isConfigured()) {
            notifyResult(callback, false, "尚未配置阿里云百炼 API Key，请先在系统配置中填写");
            return;
        }
        if (!dialInFlight.compareAndSet(false, true)) {
            notifyResult(callback, false, "正在发起拨号，请勿重复操作");
            return;
        }
        Context appContext = context.getApplicationContext();
        CallRepository.get(appContext).beginAttempt(agentId, customerId, customerName, sanitizedPhone, note,
                new RepositoryCallback<CallRepository.AttemptHandle>() {
                    @Override
                    public void onSuccess(CallRepository.AttemptHandle handle) {
                        AgentRepository.get(appContext).loadById(agentId, new RepositoryCallback<com.huixin.outbound.data.db.entity.AgentEntity>() {
                            @Override
                            public void onSuccess(com.huixin.outbound.data.db.entity.AgentEntity agent) {
                                // 先让 CallSessionManager 进入 callActive 态再发布 CallSession，避免后台 20ms HFP tick 误清理刚发起的拨号快照
                                CallSessionManager.get().prepareCall(
                                        agent, agentId, customerId, customerName, sanitizedPhone);
                                CallSessionManager.get().setActiveCallIds(
                                        handle.recordId, handle.attemptId, customerId, customerName, sanitizedPhone);
                                CallSession.get().begin(handle.recordId, handle.attemptId, agentId,
                                        agent == null ? "" : agent.shortName,
                                        agent == null ? "" : agent.avatarUri,
                                        customerId, customerName, sanitizedPhone, stageTotal);
                                OutboundCallService.start(appContext);
                                startHardwareDial(sanitizedPhone, callback);
                            }

                            @Override
                            public void onError(Throwable error) {
                                Logger.e(TAG, "load agent failed", error);
                                CallSessionManager.get().prepareCall(agentId, customerId, customerName, sanitizedPhone);
                                CallSessionManager.get().setActiveCallIds(
                                        handle.recordId, handle.attemptId, customerId, customerName, sanitizedPhone);
                                CallSession.get().begin(handle.recordId, handle.attemptId, agentId, "", "",
                                        customerId, customerName, sanitizedPhone, stageTotal);
                                OutboundCallService.start(appContext);
                                startHardwareDial(sanitizedPhone, callback);
                            }
                        });
                    }

                    @Override
                    public void onError(Throwable error) {
                        dialInFlight.set(false);
                        Logger.e(TAG, "begin attempt failed", error);
                        notifyResult(callback, false, "通话档案创建失败：" + messageOf(error));
                    }
                });
    }

    private void startHardwareDial(String phone, DialResultCallback callback) {
        HfpCallLink link = hfpCallLink;
        if (link == null) {
            dialInFlight.set(false);
            CallSessionManager.get().endCall(false, "HFP 未连接");
            notifyResult(callback, false, "HFP 未连接");
            return;
        }
        link.dial(phone, (success, message) -> {
            dialInFlight.set(false);
            if (!success) {
                CallSessionManager.get().endCall(false, message == null ? "拨号失败" : message);
                CallSession.get().end();
            }
            notifyResult(callback, success, message);
        });
    }

    static String sanitizePhoneNumber(String phone) {
        if (phone == null) {
            return "";
        }
        return phone.replace('\r', ' ').replace('\n', ' ').replace(';', ' ').trim();
    }

    /**
     * 挂断当前通话（统一入口）。
     *
     * <p>只结束当前通话会话，不停止前台服务——批量任务需要继续调度下一通；
     * 若 AT+CHUP 下发瞬断失败则 250ms 后自动补发一次，并置 1.5s 挂断清空保护窗防止下一通连环撞车。
     */
    public void hangup(Context context) {
        HfpCallLink link = hfpCallLink;
        hangupWaitUntilMs = System.currentTimeMillis() + 1500L;
        if (link != null) {
            String err = link.hangupChecked();
            if (err != null) {
                Logger.w(TAG, "hangup send failed, retry in 250ms: " + err);
                hangupHandler.postDelayed(() -> {
                    HfpCallLink current = hfpCallLink;
                    if (current != null && current.isReady()) {
                        current.hangupChecked();
                    }
                }, 250L);
            }
        }
        CallSessionManager.get().endCall(true, "通话挂断");
    }

    public void setMuted(boolean muted) {
        HfpCallLink link = hfpCallLink;
        if (link != null) {
            link.setMuted(muted);
        }
        CallSession.get().setMuted(muted);
    }

    public void setHumanTakeover(Context context, boolean takeover) {
        if (takeover && context != null) {
            OutboundCallService.promoteMicrophone(context);
        }
        CallSessionManager.get().setHumanTakeover(takeover);
        HfpCallLink link = hfpCallLink;
        if (link != null) {
            link.setHumanTakeover(takeover);
        }
        CallSession.get().setHumanTakeover(takeover);
    }

    /** 人工耳语：注入到下一轮 LLM 上下文，客户不可见。 */
    public void sendWhisper(String text) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        HfpCallLink link = hfpCallLink;
        if (link != null) {
            link.sendWhisper(text.trim());
        }
    }

    private static void notifyResult(DialResultCallback callback, boolean success, String message) {
        if (callback != null) {
            callback.onResult(success, message);
        }
    }

    private static String messageOf(Throwable error) {
        return error == null || error.getMessage() == null ? "未知错误" : error.getMessage();
    }
}
