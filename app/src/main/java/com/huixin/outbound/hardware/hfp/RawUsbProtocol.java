package com.huixin.outbound.hardware.hfp;

enum RawUsbProtocol {
    /** 标准 USB 蓝牙传输（class E0/01/01）：命令走 EP0、事件走中断 IN、ACL 走批量 IN/OUT。 */
    USB_HCI,
    /** 厂商私有 H4 风格批量传输。 */
    H4_BULK
}
