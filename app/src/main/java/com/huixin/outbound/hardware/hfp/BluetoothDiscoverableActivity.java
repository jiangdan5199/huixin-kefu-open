package com.huixin.outbound.hardware.hfp;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.huixin.outbound.util.Logger;
import com.huixin.outbound.util.PermissionHelper;

/**
 * 蓝牙开启检查与配对引导中转页：
 * <ol>
 *   <li>先检查本机蓝牙权限与开关状态，未开启则拉起系统「开启蓝牙」授权/设置页；</li>
 *   <li>蓝牙开启后再确认 USB 适配器就绪，必要时拉起系统蓝牙可被发现/列表页，让本机或目标手机快速完成连接。</li>
 * </ol>
 */
public class BluetoothDiscoverableActivity extends Activity {

    private static final String TAG = "BtDiscoverable";
    private static final int REQ_ENABLE_BT = 301;
    private static final int REQ_DISCOVERABLE_BT = 302;
    private static final long FINISH_DELAY_MS = 2200L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean openedSystemStep;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        runStep(false);
    }

    private void runStep(boolean afterEnableAttempt) {
        BluetoothStateHelper.Status btStatus = BluetoothStateHelper.getStatus(this);
        if (btStatus == BluetoothStateHelper.Status.NO_ADAPTER) {
            Toast.makeText(this, "当前设备不支持本机蓝牙，请用另一台手机搜索适配器配对", Toast.LENGTH_LONG).show();
            proceedAdapterReady(true);
            return;
        }
        if (btStatus == BluetoothStateHelper.Status.PERMISSION_MISSING) {
            Toast.makeText(this, "请先授予「蓝牙连接 / 扫描 / 可被发现」权限后再配对", Toast.LENGTH_LONG).show();
            PermissionHelper.openAppSettings(this);
            finish();
            return;
        }
        if (btStatus == BluetoothStateHelper.Status.DISABLED) {
            if (!afterEnableAttempt && !openedSystemStep) {
                openedSystemStep = true;
                Toast.makeText(this, "检测到本机蓝牙未开启，正在跳转开启…", Toast.LENGTH_SHORT).show();
                try {
                    startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
                    return;
                } catch (Throwable error) {
                    Logger.w(TAG, "ACTION_REQUEST_ENABLE failed, open BT settings", error);
                }
            }
            Toast.makeText(this, "请在系统设置中开启手机蓝牙后再返回配对", Toast.LENGTH_LONG).show();
            BluetoothStateHelper.openBluetoothSettings(this);
            finish();
            return;
        }

        proceedAdapterReady(afterEnableAttempt);
    }

    private void proceedAdapterReady(boolean fromEnableResult) {
        HfpBridgeController controller = HfpBridgeController.get(this);
        controller.autoConnectOrSearch();
        String localName = controller.getLocalName();
        boolean adapterReady = controller.currentState().adapterReady();
        if (!adapterReady) {
            Toast.makeText(this,
                    fromEnableResult
                            ? "本机蓝牙已开启，请再插入 USB 蓝牙适配器即可自动搜索"
                            : "USB 蓝牙适配器未就绪：请先插入适配器，插入后会自动开始",
                    Toast.LENGTH_LONG).show();
            Logger.w(TAG, "discoverable requested but adapter not ready");
            finishAfterDelay();
            return;
        }

        // 本机蓝牙已开启且适配器就绪：触发可发现/打开系统蓝牙页，既能让附近搜索发现，也方便用户在蓝牙列表中点选适配器
        if (!openedSystemStep || fromEnableResult) {
            if (BluetoothStateHelper.hasBluetoothAdvertisePermission(this)) {
                try {
                    Intent discoverable = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
                    discoverable.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,
                            BluetoothStateHelper.DEFAULT_DISCOVERABLE_SECONDS);
                    startActivityForResult(discoverable, REQ_DISCOVERABLE_BT);
                    Toast.makeText(this,
                            "请允许本机短暂可被发现，或直接在蓝牙列表点击「" + localName + "」连接",
                            Toast.LENGTH_LONG).show();
                    return;
                } catch (Throwable error) {
                    Logger.w(TAG, "ACTION_REQUEST_DISCOVERABLE unavailable, fallback to BT settings", error);
                }
            }
            BluetoothStateHelper.openBluetoothSettings(this);
        }
        Toast.makeText(this,
                "适配器「" + localName + "」已就绪，请在蓝牙列表点击它连接或保持该页面可见",
                Toast.LENGTH_LONG).show();
        Logger.i(TAG, "bt check & discoverable hint shown name=" + localName
                + " bound=" + controller.getBoundMac());
        finishAfterDelay();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT) {
            if (BluetoothStateHelper.isBluetoothEnabled(this) || resultCode == RESULT_OK) {
                runStep(true);
            } else {
                Toast.makeText(this, "未开启蓝牙，请在系统蓝牙设置中手动打开", Toast.LENGTH_LONG).show();
                BluetoothStateHelper.openBluetoothSettings(this);
                finish();
            }
            return;
        }
        if (requestCode == REQ_DISCOVERABLE_BT) {
            HfpBridgeController controller = HfpBridgeController.get(this);
            Toast.makeText(this,
                    "请保持手机可见并等待扫描，或打开系统蓝牙点选「" + controller.getLocalName() + "」",
                    Toast.LENGTH_LONG).show();
            finish();
        }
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
