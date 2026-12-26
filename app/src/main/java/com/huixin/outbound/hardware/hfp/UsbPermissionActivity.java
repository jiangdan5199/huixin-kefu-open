package com.huixin.outbound.hardware.hfp;

import android.app.Activity;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Bundle;

import androidx.core.content.IntentCompat;

import com.huixin.outbound.service.call.OutboundCallService;
import com.huixin.outbound.util.Logger;

/**
 * USB 设备接入时的权限申请中转页（透明、无任务栈）。
 */
public class UsbPermissionActivity extends Activity {

    private static final String TAG = "UsbPermission";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        UsbManager manager = (UsbManager) getSystemService(USB_SERVICE);
        UsbDevice device = intent == null ? null
                : IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice.class);
        UsbBtDongleManager dongleManager = UsbBtDongleManager.getInstance(this);
        if (manager == null || device == null || !dongleManager.isBluetoothDevice(device)) {
            if (device != null) {
                Logger.d(TAG, "ignore non-bluetooth usb device in permission activity: "
                        + device.getVendorId() + ":" + device.getProductId());
            }
            finish();
            return;
        }
        Logger.i(TAG, "usb device attached: " + device.getVendorId() + ":" + device.getProductId());
        OutboundCallService.start(this);
        if (manager.hasPermission(device)) {
            dongleManager.onDeviceAttached(device);
            finish();
            return;
        }
        dongleManager.requestPermissionFromAttach(device, this);
    }
}
