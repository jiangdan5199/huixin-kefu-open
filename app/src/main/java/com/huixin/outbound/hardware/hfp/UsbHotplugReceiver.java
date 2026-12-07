package com.huixin.outbound.hardware.hfp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import androidx.core.content.IntentCompat;

import com.huixin.outbound.util.Logger;

/**
 * USB OTG 热拔插监听：拔出立即停音频、暂停任务；插入自动重载固件并回连。
 */
public class UsbHotplugReceiver extends BroadcastReceiver {

    private static final String TAG = "UsbHotplug";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) {
            return;
        }
        UsbDevice device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice.class);
        switch (action) {
            case UsbManager.ACTION_USB_DEVICE_ATTACHED:
            case UsbBtDongleManager.ACTION_USB_ATTACHED:
                Logger.i(TAG, "usb attached");
                UsbBtDongleManager.getInstance(context).onDeviceAttached(device);
                break;
            case UsbManager.ACTION_USB_DEVICE_DETACHED:
                Logger.w(TAG, "usb detached");
                UsbBtDongleManager.getInstance(context).onDeviceDetached(device);
                break;
            default:
                break;
        }
    }
}
