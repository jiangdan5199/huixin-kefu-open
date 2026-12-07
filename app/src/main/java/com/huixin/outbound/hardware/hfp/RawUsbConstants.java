package com.huixin.outbound.hardware.hfp;

/**
 * RAW USB 传输层各实现类共享的常量：日志 TAG 与 SCO 帧长度阈值。
 */
final class RawUsbConstants {

    static final String TAG = "RawUsb";
    static final int SCO_HCI_HEADER_BYTES = 3;
    static final int SCO_DEFAULT_HCI_PACKET_BYTES = SCO_HCI_HEADER_BYTES + 60;

    private RawUsbConstants() {
    }
}
