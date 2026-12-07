package com.huixin.outbound.hardware.hfp;

/**
 * 原生 HFP 栈回传事件。字段顺序与 JNI 构造函数签名 (III[BLjava/lang/String;)V 严格对应。
 */
public class HfpNativeEvent {

    /** 事件类型常量。 */
    public static final class Type {
        public static final int OUTBOUND_HCI = 1;
        public static final int OUTBOUND_RFCOMM = 2;
        public static final int STATUS = 3;
        public static final int DEVICE_FOUND = 4;
        public static final int AUDIO_MIXED = 5;
        public static final int SCO_AUDIO = 6;

        private Type() {
        }
    }

    /** 链路阶段常量。 */
    public static final class Stage {
        public static final int IDLE = 0;
        public static final int USB_READY = 1;
        public static final int STACK_INIT = 2;
        public static final int INQUIRY = 3;
        public static final int PAIRING = 4;
        public static final int ACL_CONNECTED = 5;
        public static final int L2CAP_CONNECTED = 6;
        public static final int SDP_DONE = 7;
        public static final int RFCOMM_CONNECTED = 8;
        public static final int HFP_SLC = 9;
        public static final int SCO_ACTIVE = 10;
        public static final int AUDIO_STREAMING = 11;
        public static final int READY = 12;
        public static final int ERROR = 13;

        private Stage() {
        }

        /**
         * 阶段名（面向用户的唯一文案来源）。
         *
         * <p>约定：只有建立 HFP 服务链路（SLC）之后才允许出现「已连接」字样。此前各阶段
         * 一律用「就绪 / 搜索 / 建链中」描述——曾经把 USB 传输就绪命名为「USB 已连接」，
         * 导致插入适配器瞬间四处界面都显示“已连接”，而实际并未连上目标手机。
         */
        public static String name(int stage) {
            switch (stage) {
                case IDLE:
                    return "空闲";
                case USB_READY:
                    return "适配器就绪";
                case STACK_INIT:
                    return "适配器初始化";
                case INQUIRY:
                    return "搜索手机";
                case PAIRING:
                    return "配对手机中";
                case ACL_CONNECTED:
                    return "已连上手机（建链中 1/4）";
                case L2CAP_CONNECTED:
                    return "已连上手机（建链中 2/4）";
                case SDP_DONE:
                    return "已连上手机（建链中 3/4）";
                case RFCOMM_CONNECTED:
                    return "已连上手机（建链中 4/4）";
                case HFP_SLC:
                    return "HFP 已连接";
                case SCO_ACTIVE:
                    return "SCO 已建立";
                case AUDIO_STREAMING:
                    return "音频流传输中";
                case READY:
                    return "HFP 已就绪";
                case ERROR:
                    return "链路异常";
                default:
                    return "未知阶段";
            }
        }

        /** 是否已建立可拨号的 HFP 服务链路（只有这一档才算「已连接」）。 */
        public static boolean isLinkReady(int stage) {
            return stage == HFP_SLC || stage == SCO_ACTIVE
                    || stage == AUDIO_STREAMING || stage == READY;
        }

        /** USB 传输是否就绪（只代表适配器可用，不代表连上手机）。 */
        public static boolean isAdapterReady(int stage) {
            return stage >= USB_READY && stage != ERROR;
        }

        /** 是否处于「连接目标手机」的过程阶段。 */
        public static boolean isLinkProgress(int stage) {
            return stage >= ACL_CONNECTED && stage < HFP_SLC;
        }

        /** 是否正在搜索附近设备。 */
        public static boolean isSearching(int stage) {
            return stage == INQUIRY;
        }
    }

    public final int type;
    public final int stage;
    public final int code;
    public final byte[] payload;
    public final String message;

    public HfpNativeEvent(int type, int stage, int code, byte[] payload, String message) {
        this.type = type;
        this.stage = stage;
        this.code = code;
        this.payload = payload == null ? new byte[0] : payload;
        this.message = message == null ? "" : message;
    }

    public boolean isStatus() {
        return type == Type.STATUS;
    }

    public boolean isScoAudio() {
        return type == Type.SCO_AUDIO;
    }

    public boolean isOutboundHci() {
        return type == Type.OUTBOUND_HCI;
    }

    public boolean isDeviceFound() {
        return type == Type.DEVICE_FOUND;
    }

    @Override
    public String toString() {
        return "HfpNativeEvent{type=" + type + ", stage=" + stage + ", code=" + code
                + ", payload=" + payload.length + "B, message='" + message + "'}";
    }
}
