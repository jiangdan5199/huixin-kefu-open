package com.huixin.outbound.hardware.hfp;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

import java.util.List;
import java.util.Locale;

/**
 * RAW USB 传输层的接口 / 端点 / 设备描述辅助，供日志拼装复用。
 */
final class RawUsbLog {

    private RawUsbLog() {
    }

    static String describeError(Throwable error) {
        return error.getClass().getSimpleName() + ":" + (error.getMessage() == null ? "unknown" : error.getMessage());
    }

    static String interfaceIdentity(UsbInterface intf) {
        return intf.getId() + ":" + intf.getAlternateSetting() + ":" + intf.getInterfaceClass()
                + ":" + intf.getInterfaceSubclass() + ":" + intf.getInterfaceProtocol();
    }

    static String describeInterface(UsbInterface intf) {
        return intf.getId() + "@" + intf.getAlternateSetting();
    }

    static int addressOf(UsbEndpoint endpoint) {
        return endpoint == null ? -1 : endpoint.getAddress();
    }

    static String describeEndpoint(UsbEndpoint endpoint) {
        if (endpoint == null) {
            return "null";
        }
        String typeName;
        switch (endpoint.getType()) {
            case UsbConstants.USB_ENDPOINT_XFER_BULK:
                typeName = "bulk";
                break;
            case UsbConstants.USB_ENDPOINT_XFER_INT:
                typeName = "int";
                break;
            case UsbConstants.USB_ENDPOINT_XFER_ISOC:
                typeName = "isoc";
                break;
            case UsbConstants.USB_ENDPOINT_XFER_CONTROL:
                typeName = "ctrl";
                break;
            default:
                typeName = String.valueOf(endpoint.getType());
                break;
        }
        return String.format(Locale.US, "0x%02X(%s,%s,mps=%d)", endpoint.getAddress(), typeName,
                endpoint.getDirection() == UsbConstants.USB_DIR_IN ? "in" : "out", endpoint.getMaxPacketSize());
    }

    static String describeDevice(UsbDevice device) {
        StringBuilder summary = new StringBuilder(String.format(Locale.US,
                "name=%s vid=0x%04X pid=0x%04X ifaces=%d", device.getDeviceName(), device.getVendorId(),
                device.getProductId(), device.getInterfaceCount()));
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            summary.append(String.format(Locale.US, " | if%d(class=%d sub=%d proto=%d ep=%d)", i,
                    intf.getInterfaceClass(), intf.getInterfaceSubclass(), intf.getInterfaceProtocol(),
                    intf.getEndpointCount()));
        }
        return summary.toString();
    }

    static String joinAlts(List<Integer> alts) {
        StringBuilder builder = new StringBuilder();
        for (Integer alt : alts) {
            if (builder.length() > 0) {
                builder.append(',');
            }
            builder.append(alt);
        }
        return builder.toString();
    }
}
