package com.huixin.outbound.hardware.hfp;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.huixin.outbound.util.Logger;

/**
 * 「让目标手机找到适配器」配对中转页。
 *
 * <p>关键修正：可发现的是 **USB 蓝牙适配器**，不是这台手机。
 * 原生初始化序列已经下发 {@code Enable Inquiry/Page Scan (discoverable/connectable)}，
 * 适配器本身就一直处于可被搜索/可被连接状态。此前这里对「本机蓝牙」调用
 * {@code ACTION_REQUEST_DISCOVERABLE}，结果是把**这台手机**变成可被发现，
 * 适配器 Inquiry 时反而把自己这台手机搜出来（界面上出现“本机 MAC”），
 * 且目标手机并不需要本机蓝牙可见才能连适配器。
 *
 * <p>因此本页只做三件事：确认适配器就绪 → 告知广播名与操作步骤 → 触发一次链路准备
 * （已绑定则直连，未绑定则适配器侧继续等待/搜索）。
 */
public class BluetoothDiscoverableActivity extends Activity {

    private static final String TAG = "BtDiscoverable";
    private static final long FINISH_DELAY_MS = 2200L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HfpBridgeController controller = HfpBridgeController.get(this);

        boolean adapterReady = controller.currentState().adapterReady();
        String localName = controller.getLocalName();
        if (!adapterReady) {
            Toast.makeText(this, "USB 蓝牙适配器未就绪：请先插入适配器，插入后会自动开始", Toast.LENGTH_LONG).show();
            Logger.w(TAG, "discoverable requested but adapter not ready");
            finishAfterDelay();
            return;
        }

        // 适配器已由原生置为可发现/可连接：这里只负责把链路准备好（绑定过则直连，未绑定则等着连）
        controller.autoConnectOrSearch();
        BluetoothAdapter phoneAdapter = BluetoothAdapter.getDefaultAdapter();
        boolean phoneBtDisabled = false;
        try {
            phoneBtDisabled = phoneAdapter != null && !phoneAdapter.isEnabled();
        } catch (SecurityException ignored) {
            // 部分 Android 12+ ROM 对默认适配器访问受限，忽略即可
        }
        String hint = "适配器「" + localName + "」已可被搜索，请在目标手机蓝牙列表中选择它配对"
                + (phoneBtDisabled ? "（本机蓝牙无需开启）" : "");
        Toast.makeText(this, hint, Toast.LENGTH_LONG).show();
        Logger.i(TAG, "adapter passive-discoverable hint shown name=" + localName
                + " bound=" + controller.getBoundMac());
        finishAfterDelay();
    }

    private void finishAfterDelay() {
        mainHandler.postDelayed(this::finish, FINISH_DELAY_MS);
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    /** 保留入口签名，供旧调用方（Intent 带 EXTRA_REQUEST_SOURCE）兼容。 */
    @SuppressWarnings("unused")
    public static Intent buildIntent(android.content.Context context, String source) {
        Intent intent = new Intent(context, BluetoothDiscoverableActivity.class);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return intent;
    }
}
