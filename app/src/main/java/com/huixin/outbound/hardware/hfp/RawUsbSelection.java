package com.huixin.outbound.hardware.hfp;

import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

import java.util.List;

/** 端点选择结果：命令接口、待认领接口、ACL / 事件 / SCO 端点与协议类型。 */
final class RawUsbSelection {
    final UsbInterface commandInterface;
    final List<UsbInterface> claimedInterfaces;
    final UsbEndpoint aclInEndpoint;
    final UsbEndpoint aclOutEndpoint;
    final UsbEndpoint eventEndpoint;
    final UsbInterface scoInterface;
    final UsbEndpoint scoInEndpoint;
    final UsbEndpoint scoOutEndpoint;
    final RawUsbProtocol protocol;

    RawUsbSelection(UsbInterface commandInterface, List<UsbInterface> claimedInterfaces,
                    UsbEndpoint aclInEndpoint, UsbEndpoint aclOutEndpoint, UsbEndpoint eventEndpoint,
                    UsbInterface scoInterface, UsbEndpoint scoInEndpoint, UsbEndpoint scoOutEndpoint,
                    RawUsbProtocol protocol) {
        this.commandInterface = commandInterface;
        this.claimedInterfaces = claimedInterfaces;
        this.aclInEndpoint = aclInEndpoint;
        this.aclOutEndpoint = aclOutEndpoint;
        this.eventEndpoint = eventEndpoint;
        this.scoInterface = scoInterface;
        this.scoInEndpoint = scoInEndpoint;
        this.scoOutEndpoint = scoOutEndpoint;
        this.protocol = protocol;
    }
}
