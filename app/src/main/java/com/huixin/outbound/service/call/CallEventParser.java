package com.huixin.outbound.service.call;

import com.huixin.outbound.hardware.hfp.HfpBridgeController;
import com.huixin.outbound.hardware.hfp.HfpNativeEvent;

import java.util.Locale;

/**
 * 解析 HFP 桥接状态事件，将其映射为会话层可执行的状态迁移动作。
 */
final class CallEventParser {

    private static final String CALL_EVENT_PREFIX = "HFP call event";

    enum Type {
        NONE,
        IDLE_CLEANUP_SESSION,
        END_ACL_DISCONNECTED,
        ERROR,
        UPDATE_DIALING,
        UPDATE_RINGING,
        ON_CONNECTED,
        END_REJECTED,
        END_LOCAL_CANCEL,
        END_LOCAL_HANGUP,
        END_REMOTE_HANGUP,
        END_SETUP_CLEARED,
        END_IDLE_TEXT
    }

    static final class Outcome {
        final Type type;
        final String reason;

        Outcome(Type type, String reason) {
            this.type = type;
            this.reason = reason == null ? "" : reason;
        }
    }

    private CallEventParser() {
    }

    static Outcome parse(HfpBridgeController.State state, boolean callActive, boolean wasConnected) {
        if (state == null) {
            return new Outcome(Type.NONE, "");
        }
        return parse(state.stage, state.message, callActive, wasConnected);
    }

    static Outcome parse(int stage, String rawMessage, boolean callActive, boolean wasConnected) {
        String message = rawMessage == null ? "" : rawMessage;
        if (!callActive) {
            if (message.contains("call state idle") || message.contains("call=0 setup=0")
                    || message.contains("remote_hangup")) {
                return new Outcome(Type.IDLE_CLEANUP_SESSION, "");
            }
            return new Outcome(Type.NONE, "");
        }
        if (message.contains("ACL disconnected")) {
            return new Outcome(Type.END_ACL_DISCONNECTED, "蓝牙链路断开");
        }
        if (stage == HfpNativeEvent.Stage.ERROR) {
            return new Outcome(Type.ERROR, "HFP 链路异常：" + message);
        }
        if (message.isEmpty()) {
            return new Outcome(Type.NONE, "");
        }
        String key = extractCallEventKey(message);
        if (key != null) {
            Outcome semantic = mapSemanticKey(key, wasConnected);
            if (semantic != null) {
                return semantic;
            }
        }
        if (message.contains("call=1") || message.contains("active=1")
                || message.contains("latch active by SCO")) {
            return new Outcome(Type.ON_CONNECTED, "");
        }
        if (message.contains("call state idle") || message.contains("call=0 setup=0")
                || message.contains("remote_hangup") || message.contains("setup_cleared")) {
            return new Outcome(Type.END_IDLE_TEXT, wasConnected ? "对方挂断" : "呼叫未接通");
        }
        if (message.contains("ring") || message.contains("alerting") || message.contains("setup=1")) {
            return new Outcome(Type.UPDATE_RINGING, "对方振铃中");
        }
        return new Outcome(Type.NONE, "");
    }

    static String extractCallEventKey(String message) {
        int index = message.indexOf(CALL_EVENT_PREFIX);
        if (index < 0) {
            return null;
        }
        String tail = message.substring(index + CALL_EVENT_PREFIX.length()).trim();
        int end = 0;
        while (end < tail.length()) {
            char c = tail.charAt(end);
            boolean isKeyChar = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
            if (!isKeyChar) {
                break;
            }
            end++;
        }
        return end == 0 ? null : tail.substring(0, end).toLowerCase(Locale.US);
    }

    private static Outcome mapSemanticKey(String key, boolean wasConnected) {
        switch (key) {
            case "outgoing_dialing":
                return new Outcome(Type.UPDATE_DIALING, "正在拨号");
            case "outgoing_alerting":
            case "incoming_ringing":
                return new Outcome(Type.UPDATE_RINGING, "对方振铃中");
            case "connected":
            case "connected_sco_rx":
                return new Outcome(Type.ON_CONNECTED, "");
            case "rejected_or_failed":
                return new Outcome(Type.END_REJECTED, "被拒接或呼叫失败");
            case "local_cancel":
                return new Outcome(Type.END_LOCAL_CANCEL, "主动取消");
            case "local_hangup_connected":
                return new Outcome(Type.END_LOCAL_HANGUP, "主动挂断");
            case "remote_hangup_connected":
                return new Outcome(Type.END_REMOTE_HANGUP, "对方挂断");
            case "setup_cleared":
                return new Outcome(Type.END_SETUP_CLEARED, wasConnected ? "通话结束" : "呼叫未接通");
            default:
                return null;
        }
    }
}
