package com.huixin.outbound.hardware.hfp;

import com.huixin.outbound.service.call.CallController;

/**
 * HFP 拨号链路实现：把统一通话控制门面的拨号、挂断、静音、接管与耳语操作委托给 {@link HfpBridgeController}。
 */
final class HfpCallLinkImpl implements CallController.HfpCallLink {

    private final HfpBridgeController controller;

    HfpCallLinkImpl(HfpBridgeController controller) {
        this.controller = controller;
    }

    @Override
    public boolean isReady() {
        return controller.isHfpReady();
    }

    @Override
    public boolean isPeerPhoneBusy() {
        return controller.isPeerPhoneBusy();
    }

    @Override
    public void dial(String phone, CallController.DialResultCallback callback) {
        if (phone == null || phone.trim().isEmpty()) {
            callback.onResult(false, "号码为空");
            return;
        }
        if (!controller.isHfpReady()) {
            // 链路未就绪时下发 ATD 会被原生栈直接丢弃，必须显式失败而不是假装成功
            callback.onResult(false, "HFP 链路未就绪，无法拨号");
            return;
        }
        String error = controller.sendAtCommandChecked("ATD" + phone.trim() + ";\r");
        if (error != null) {
            callback.onResult(false, error);
            return;
        }
        callback.onResult(true, "拨号指令已下发");
    }

    @Override
    public void hangup() {
        controller.sendAtCommand("AT+CHUP\r");
    }

    @Override
    public String hangupChecked() {
        return controller.sendAtCommandChecked("AT+CHUP\r");
    }

    @Override
    public void setMuted(boolean muted) {
        HfpBridgeController.ScoAudioBridge bridge = controller.scoAudioBridge;
        if (bridge != null) {
            bridge.setMuted(muted);
        }
    }

    @Override
    public void setHumanTakeover(boolean takeover) {
        HfpBridgeController.ScoAudioBridge bridge = controller.scoAudioBridge;
        if (bridge != null) {
            bridge.setHumanTakeover(takeover);
        }
    }

    @Override
    public void sendWhisper(String text) {
        HfpBridgeController.WhisperSink sink = controller.whisperSink;
        if (sink != null) {
            sink.offer(text);
        }
    }
}
