package com.huixin.outbound.hardware.hfp;

import java.util.Locale;

/**
 * HFP 真实服务级连接（SLC）状态追踪器（纯 Java 状态机，便于单元测试）。
 *
 * <p>核心职责：只有收到原生「HFP service level connection established」或进入音频/通话就绪阶段，
 * 才判定 {@code hfpConnected = true}；在协商完成前与建链后偶发的 L2CAP/RFCOMM 诊断状态报文
 * （例如 {@code RFCOMM rx type=...}）下，保持连接态与展示阶段稳定，防止假连接或状态抖动。
 */
final class HfpLinkStateTracker {

    static final class Snapshot {
        final int stage;
        final boolean hfpConnected;

        Snapshot(int stage, boolean hfpConnected) {
            this.stage = stage;
            this.hfpConnected = hfpConnected;
        }
    }

    private boolean hfpConnected;
    private boolean peerPhoneBusy;
    private int effectiveStage = HfpNativeEvent.Stage.IDLE;

    synchronized void reset() {
        hfpConnected = false;
        peerPhoneBusy = false;
        effectiveStage = HfpNativeEvent.Stage.IDLE;
    }

    synchronized boolean isHfpConnected() {
        return hfpConnected;
    }

    synchronized boolean isPeerPhoneBusy() {
        return peerPhoneBusy;
    }

    synchronized Snapshot current() {
        return new Snapshot(effectiveStage, hfpConnected);
    }

    synchronized Snapshot onNativeStatus(int rawStage, String rawMessage) {
        String message = rawMessage == null ? "" : rawMessage;
        String lower = message.toLowerCase(Locale.US);
        updatePeerPhoneBusyLocked(rawStage, lower);

        if (isExplicitDisconnectOrReset(rawStage, lower)) {
            if (hfpConnected && (rawStage == HfpNativeEvent.Stage.SCO_ACTIVE
                    || rawStage == HfpNativeEvent.Stage.AUDIO_STREAMING)
                    && isRfcommControlTransient(lower)) {
                effectiveStage = Math.max(effectiveStage, HfpNativeEvent.Stage.SCO_ACTIVE);
                return current();
            }
            hfpConnected = false;
            effectiveStage = rawStage;
            return current();
        }

        if (rawStage == HfpNativeEvent.Stage.ERROR) {
            // 非致命 SCO 建链失败与创建连接瞬时忙不应推翻已建好的 HFP 控制链路
            if (isNonFatalErrorWhileConnected(lower)) {
                return new Snapshot(rawStage, hfpConnected);
            }
            hfpConnected = false;
            effectiveStage = HfpNativeEvent.Stage.ERROR;
            return current();
        }

        // 未完成 SLC 前，严禁由"start HFP SLC" / "drop HFP runtime AT" / "skip control reconnect" 等消息伪造连接态
        boolean diagnosticBeforeReady = lower.contains("drop hfp runtime at")
                || lower.contains("skip control reconnect")
                || lower.contains("start hfp slc")
                || lower.contains("hfp ag feature")
                || lower.contains("hfp indicator mapping")
                || lower.contains("hfp slc retry")
                || lower.contains("hfp slc timeout retry");

        if (lower.contains("hfp service level connection established")) {
            hfpConnected = true;
            effectiveStage = Math.max(rawStage, HfpNativeEvent.Stage.HFP_SLC);
            return current();
        }

        if (!diagnosticBeforeReady && (rawStage == HfpNativeEvent.Stage.SCO_ACTIVE
                || rawStage == HfpNativeEvent.Stage.AUDIO_STREAMING
                || rawStage == HfpNativeEvent.Stage.READY)) {
            hfpConnected = true;
            effectiveStage = rawStage;
            return current();
        }

        if (hfpConnected) {
            // 已建立 HFP SLC 后，不因 L2CAP/RFCOMM 底层诊断日志回退已连接状态
            if (isDiagnosticOrTransientMessage(lower) || rawStage < HfpNativeEvent.Stage.HFP_SLC) {
                return current();
            }
            effectiveStage = rawStage;
            return current();
        }

        // 尚未建立 HFP SLC：即便原生携带 STAGE_HFP_SLC，也只推进到 RFCOMM_CONNECTED（建链中 4/4）
        int cappedStage = rawStage == HfpNativeEvent.Stage.HFP_SLC
                ? HfpNativeEvent.Stage.RFCOMM_CONNECTED
                : rawStage;
        if (isDiagnosticOrTransientMessage(lower) && effectiveStage > cappedStage) {
            return current();
        }
        effectiveStage = cappedStage;
        return current();
    }

    private static boolean isExplicitDisconnectOrReset(int rawStage, String lower) {
        if (lower.contains("acl disconnected")
                || lower.contains("acl link connected")
                || lower.contains("usb 适配器已断开")
                || lower.contains("usb transport ready")
                || lower.contains("已解绑目标手机")
                || lower.contains("链路已关闭")
                || lower.contains("rfcomm channel disconnected")
                || lower.contains("rfcomm multiplexer disconnected")
                || lower.contains("rfcomm targeted recovery")
                || lower.contains("rfcomm control channel dropped")
                || lower.contains("rfcomm timeout recovery")
                || lower.contains("l2cap rfcomm channel connected")) {
            return true;
        }
        if (rawStage == HfpNativeEvent.Stage.IDLE
                || rawStage == HfpNativeEvent.Stage.STACK_INIT
                || rawStage == HfpNativeEvent.Stage.INQUIRY
                || rawStage == HfpNativeEvent.Stage.PAIRING) {
            return true;
        }
        if (rawStage == HfpNativeEvent.Stage.USB_READY) {
            return !lower.contains("local bluetooth name")
                    && !lower.contains("蓝牙名称已更新");
        }
        return false;
    }

    /** 根据原生状态与消息严谨追踪 SCO 真实开启态；严禁以 Stage.READY(12) 误判为 SCO 开启。 */
    static boolean nextScoLinkOpen(boolean currentlyOpen, int effectiveStage, String rawMessage) {
        String lower = rawMessage == null ? "" : rawMessage.toLowerCase(Locale.US);
        if (lower.contains("sco audio link active")) {
            return true;
        }
        if (lower.contains("sco disconnected")
                || lower.contains("acl disconnected")
                || lower.contains("usb 适配器已断开")
                || lower.contains("usb transport ready")
                || effectiveStage < HfpNativeEvent.Stage.HFP_SLC
                || effectiveStage == HfpNativeEvent.Stage.ERROR) {
            return false;
        }
        return currentlyOpen;
    }

    private static boolean isRfcommControlTransient(String lower) {
        return lower.contains("rfcomm channel disconnected")
                || lower.contains("rfcomm multiplexer disconnected")
                || lower.contains("rfcomm targeted recovery")
                || lower.contains("rfcomm control channel dropped")
                || lower.contains("rfcomm timeout recovery")
                || lower.contains("l2cap rfcomm channel connected");
    }

    private static boolean isNonFatalErrorWhileConnected(String lower) {
        if (lower.contains("sco setup failed")) {
            return true;
        }
        return lower.contains("create connection")
                && (lower.contains("0x0b") || lower.contains("0x0c")
                || lower.contains("already exists")
                || lower.contains("transient busy")
                || lower.contains("command disallowed")
                || lower.contains("busy"));
    }

    private static boolean isDiagnosticOrTransientMessage(String lower) {
        return lower.contains("rfcomm rx ")
                || lower.contains("l2cap sig unhandled")
                || lower.contains("l2cap data unhandled")
                || lower.contains("non-acl disconnection ignored")
                || lower.contains("native sco ")
                || lower.contains("drop hfp runtime at")
                || lower.contains("skip control reconnect")
                || lower.contains("runtime hfp at")
                || lower.contains("local bluetooth name")
                || lower.contains("蓝牙名称已更新");
    }

    static String formatLinkText(int stage, boolean hfpConnected, String boundMac) {
        if (hfpConnected) {
            return boundMac == null || boundMac.isEmpty() ? "已连接手机" : "已连接手机 " + boundMac;
        }
        switch (stage) {
            case HfpNativeEvent.Stage.USB_READY:
            case HfpNativeEvent.Stage.STACK_INIT:
                return boundMac == null || boundMac.isEmpty()
                        ? "适配器就绪 · 未连接手机"
                        : "适配器就绪 · 正在连接 " + boundMac;
            case HfpNativeEvent.Stage.INQUIRY:
                return "适配器就绪 · 正在搜索手机";
            case HfpNativeEvent.Stage.PAIRING:
                return "正在与目标手机配对…";
            case HfpNativeEvent.Stage.ACL_CONNECTED:
            case HfpNativeEvent.Stage.L2CAP_CONNECTED:
            case HfpNativeEvent.Stage.SDP_DONE:
            case HfpNativeEvent.Stage.RFCOMM_CONNECTED:
                return "已连上手机，正在建立 HFP 链路…";
            case HfpNativeEvent.Stage.ERROR:
                return "链路异常";
            default:
                return "未连接";
        }
    }

    static String checkAtDispatchError(java.util.List<HfpNativeEvent> events) {
        if (events == null || events.isEmpty()) {
            return "HFP 拨号指令未下发，请检查蓝牙连接状态";
        }
        boolean hasOutbound = false;
        for (HfpNativeEvent event : events) {
            if (event == null) {
                continue;
            }
            if (event.isOutboundHci()) {
                hasOutbound = true;
            }
            if (event.isStatus() && event.message != null && event.message.contains("drop HFP runtime AT")) {
                return "HFP 控制链路未就绪（" + event.message + "）";
            }
        }
        return hasOutbound ? null : "HFP 拨号指令未下发，请检查蓝牙连接状态";
    }

    private void updatePeerPhoneBusyLocked(int rawStage, String lower) {
        if (lower.contains("call state idle")
                || lower.contains("call=0 setup=0")
                || lower.contains("remote_hangup")
                || lower.contains("local_hangup_connected")
                || lower.contains("local_cancel")
                || lower.contains("setup_cleared")
                || lower.contains("rejected_or_failed")
                || lower.contains("acl disconnected")
                || lower.contains("usb 适配器已断开")
                || lower.contains("链路已关闭")
                || rawStage == HfpNativeEvent.Stage.IDLE) {
            peerPhoneBusy = false;
            return;
        }
        if (lower.contains("incoming_ringing")
                || lower.contains("incoming ring detected")
                || lower.contains("outgoing_dialing")
                || lower.contains("outgoing_alerting")
                || lower.contains("call=1")
                || lower.contains("setup=1")
                || lower.contains("setup=2")
                || lower.contains("setup=3")
                || lower.contains("active=1")
                || lower.contains("sco_audio_preempted")) {
            peerPhoneBusy = true;
        }
    }
}
