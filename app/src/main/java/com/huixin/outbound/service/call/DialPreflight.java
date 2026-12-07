package com.huixin.outbound.service.call;

import android.content.Context;

import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.service.ai.BailianConfig;
import com.huixin.outbound.util.PhoneUtil;

/**
 * 拨号前环境预检：统一判定「这一通该走哪条链路、能不能拨」。
 *
 * <p>两条链路的语义完全不同，必须在发起前明确：
 * <ul>
 *   <li><b>AI 模式（AT / HFP）</b>：经 USB 蓝牙适配器 + HFP 走目标手机线路，AI 全程对话、录音、转写与意向分析。</li>
 *   <li><b>系统直拨</b>：HFP 未连接时的降级路径，用本机 SIM 卡直接拨出，<b>没有 AI 对话、没有录音与纪要</b>。</li>
 * </ul>
 *
 * <p>策略：手动拨号允许降级到系统直拨；批量任务只能走 AI 模式，环境不满足时直接阻断启动。
 */
public final class DialPreflight {

    /** 本通拨号应走的链路。 */
    public enum Mode {
        /** AI 模式：HFP + 百炼全双工。 */
        AI,
        /** 系统直拨：本机 SIM 卡，无 AI 与录音。 */
        SYSTEM,
        /** 不允许拨号，{@link Result#message} 给出原因。 */
        BLOCKED
    }

    /** 预检结论。 */
    public static final class Result {
        public final Mode mode;
        /** 用户可读的原因（BLOCKED 时为阻断原因，SYSTEM 时为降级说明）。 */
        public final String message;
        public final boolean hfpReady;
        public final boolean aiConfigured;

        Result(Mode mode, String message, boolean hfpReady, boolean aiConfigured) {
            this.mode = mode;
            this.message = message;
            this.hfpReady = hfpReady;
            this.aiConfigured = aiConfigured;
        }

        public boolean canDial() {
            return mode != Mode.BLOCKED;
        }
    }

    private DialPreflight() {
    }

    /**
     * 手动拨号预检：HFP 已连接走 AI 模式，未连接则降级为系统直拨。
     *
     * @param phone 号码（内部归一化后校验）
     */
    public static Result manual(Context context, String phone) {
        String normalized = PhoneUtil.normalize(phone);
        if (!PhoneUtil.isValid(normalized)) {
            return blocked("请输入有效的拨打号码", false, false);
        }
        if (CallSession.get().current().isActive()) {
            return blocked("当前已有通话进行中", false, false);
        }
        boolean hfpReady = CallController.get().isHfpReady();
        boolean aiReady = isAiConfigured(context);
        if (!hfpReady) {
            return new Result(Mode.SYSTEM,
                    "未连接 HFP：本次改用本机系统直拨（无 AI 对话、无录音与纪要）", false, aiReady);
        }
        if (!aiReady) {
            return blocked("已连接 HFP 但尚未配置阿里云百炼 API Key，无法发起 AI 通话；"
                    + "可先在系统配置中完成配置，或断开 HFP 后使用系统直拨", true, false);
        }
        return new Result(Mode.AI, "", true, true);
    }

    /**
     * 批量任务启动预检：任务只允许 AI 模式，任何一项不满足都阻断启动。
     */
    public static Result task(Context context) {
        if (CallSession.get().current().isActive()) {
            return blocked("当前已有通话进行中，请等待通话结束后再启动任务", false, false);
        }
        boolean hfpReady = CallController.get().isHfpReady();
        if (!hfpReady) {
            return blocked("HFP 未连接：任务只能走 AI 模式，请先在系统配置中绑定目标手机", false, false);
        }
        if (!isAiConfigured(context)) {
            return blocked("尚未配置阿里云百炼 API Key：任务只能走 AI 模式，请先在系统配置中填写", true, false);
        }
        return new Result(Mode.AI, "", true, true);
    }

    private static boolean isAiConfigured(Context context) {
        if (context == null) {
            return false;
        }
        return BailianConfig.from(SecurePrefsManager.get(context.getApplicationContext())).isConfigured();
    }

    private static Result blocked(String message, boolean hfpReady, boolean aiConfigured) {
        return new Result(Mode.BLOCKED, message, hfpReady, aiConfigured);
    }
}
