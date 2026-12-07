package com.huixin.outbound.ui.settings;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.lifecycle.Observer;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.huixin.outbound.R;
import com.huixin.outbound.data.prefs.SecurePrefsManager;
import com.huixin.outbound.hardware.hfp.BluetoothDiscoverableActivity;
import com.huixin.outbound.hardware.hfp.DiscoveredDevice;
import com.huixin.outbound.hardware.hfp.HfpBridgeController;
import com.huixin.outbound.hardware.hfp.HfpNativeEvent;
import com.huixin.outbound.hardware.hfp.UsbBtDongleManager;
import com.huixin.outbound.ui.common.HuixinBottomSheetDialog;

import java.util.List;
import java.util.Locale;

/**
 * 硬件连接与蓝牙配对弹窗：适配器就绪后自动搜索附近设备，点选目标手机即「绑定 + 连接」。
 *
 * <p>配对走 SSP（安全简单配对），界面不展示传统 PIN；支持双语义状态胶囊、设备列表绑定、
 * 手动 MAC 输入与适配器广播名修改。
 */
public final class HfpPairingDialog {

    /** 一次 Inquiry 最长约 61 秒，超时后停止「搜索中」提示，避免界面永久卡住。 */
    private static final long SEARCH_TIMEOUT_MS = 75_000L;

    private HfpPairingDialog() {
    }

    public static void show(Context context) {
        if (context == null) {
            return;
        }
        SecurePrefsManager prefs = SecurePrefsManager.get(context);
        HfpBridgeController controller = HfpBridgeController.get(context);
        UsbBtDongleManager dongle = UsbBtDongleManager.getInstance(context);

        HuixinBottomSheetDialog dialog = new HuixinBottomSheetDialog(context, R.style.Theme_HuixinOutbound_BottomSheet);
        dialog.expandOnShow();
        LayoutInflater inflater = LayoutInflater.from(context);
        View content = inflater.inflate(R.layout.dialog_hfp_pairing, null, false);
        dialog.setContentView(content);

        View usbPill = content.findViewById(R.id.hfpUsbPill);
        View usbDot = content.findViewById(R.id.hfpUsbDot);
        TextView usbStatus = content.findViewById(R.id.hfpUsbStatus);
        View linkPill = content.findViewById(R.id.hfpLinkPill);
        View linkDot = content.findViewById(R.id.hfpLinkDot);
        TextView linkPillText = content.findViewById(R.id.hfpLinkPillText);
        TextView linkStatus = content.findViewById(R.id.hfpLinkStatus);
        TextView targetMacValue = content.findViewById(R.id.hfpTargetMac);
        TextView searchState = content.findViewById(R.id.hfpSearchState);
        LinearLayout deviceList = content.findViewById(R.id.hfpDeviceList);
        TextView deviceEmpty = content.findViewById(R.id.hfpDeviceEmpty);
        View guideRow = content.findViewById(R.id.hfpGuideRow);
        TextView guideText = content.findViewById(R.id.hfpGuideText);
        TextView guideAction = content.findViewById(R.id.hfpGuideAction);
        EditText nameInput = content.findViewById(R.id.hfpNameInput);
        TextView unbindButton = content.findViewById(R.id.hfpUnbind);
        TextView discoverableButton = content.findViewById(R.id.hfpDiscoverable);
        TextView saveNameButton = content.findViewById(R.id.hfpSaveName);
        TextView searchButton = content.findViewById(R.id.hfpSearch);
        View closeButton = content.findViewById(R.id.hfpClose);
        View doneButton = content.findViewById(R.id.hfpDone);

        nameInput.setText(prefs.getLocalName());
        renderTargetMac(targetMacValue, prefs.getBoundMac());
        dongle.refreshState();
        renderUsbPill(usbPill, usbDot, usbStatus, dongle.getState());
        renderLinkState(linkPill, linkDot, linkPillText, linkStatus, controller.currentState());
        syncUnbindVisibility(unbindButton, prefs);

        final BottomSheetDialog dialogRef = dialog;
        final boolean autoSearch = dongle.getState() == UsbBtDongleManager.STATE_CONNECTED
                && prefs.getBoundMac().isEmpty();
        final boolean[] searching = {autoSearch};
        final Handler uiHandler = new Handler(Looper.getMainLooper());
        final Runnable[] renderDevicesRef = {null};
        final Runnable[] triggerDiscoveryRef = {null};
        final Runnable searchTimeout = () -> {
            if (!searching[0]) {
                return;
            }
            searching[0] = false;
            searchState.setText("暂未发现设备");
            deviceEmpty.setVisibility(View.VISIBLE);
            deviceEmpty.setText("目标手机需停留在蓝牙设置页（可被发现），或在手机蓝牙列表中选择适配器配对");
            updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                    controller.observeDiscovered().getValue(), false, triggerDiscoveryRef[0]);
        };
        triggerDiscoveryRef[0] = () -> {
            if (dongle.getState() != UsbBtDongleManager.STATE_CONNECTED) {
                if (dongle.getState() == UsbBtDongleManager.STATE_PERMISSION_REQUIRED
                        || dongle.getState() == UsbBtDongleManager.STATE_PERMISSION_DENIED) {
                    dongle.requestPermissionForBestCandidate(null);
                    linkStatus.setText("正在请求 USB 蓝牙适配器授权…");
                } else {
                    dongle.refreshState();
                    linkStatus.setText("USB 蓝牙适配器未就绪，请先插入适配器");
                }
                updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                        controller.observeDiscovered().getValue(), false, triggerDiscoveryRef[0]);
                return;
            }
            searching[0] = true;
            uiHandler.removeCallbacks(searchTimeout);
            uiHandler.postDelayed(searchTimeout, SEARCH_TIMEOUT_MS);
            guideRow.setVisibility(View.GONE);
            searchState.setText("搜索中…");
            deviceEmpty.setVisibility(View.VISIBLE);
            deviceEmpty.setText("正在搜索附近蓝牙设备…");
            controller.startDiscovery((success, message) -> {
                if (!dialogRef.isShowing()) {
                    return;
                }
                linkStatus.setText(message);
                if (!success) {
                    searching[0] = false;
                    uiHandler.removeCallbacks(searchTimeout);
                    updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                            controller.observeDiscovered().getValue(), false, triggerDiscoveryRef[0]);
                }
            });
        };

        final UsbBtDongleManager.Listener usbListener = new UsbBtDongleManager.Listener() {
            @Override
            public void onUsbStateChanged(int state, android.hardware.usb.UsbDevice device) {
                uiHandler.post(() -> {
                    if (!dialogRef.isShowing()) {
                        return;
                    }
                    renderUsbPill(usbPill, usbDot, usbStatus, state);
                    if (state != UsbBtDongleManager.STATE_CONNECTED) {
                        searching[0] = false;
                        uiHandler.removeCallbacks(searchTimeout);
                        searchState.setText(state == UsbBtDongleManager.STATE_PERMISSION_REQUIRED
                                || state == UsbBtDongleManager.STATE_PERMISSION_DENIED
                                ? "等待 USB 授权" : "适配器已断开");
                        updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                                controller.observeDiscovered().getValue(), false, triggerDiscoveryRef[0]);
                    }
                });
            }

            @Override
            public void onUsbConnectionReady(android.hardware.usb.UsbDevice device,
                                             android.hardware.usb.UsbDeviceConnection connection) {
                uiHandler.post(() -> {
                    if (!dialogRef.isShowing()) {
                        return;
                    }
                    renderUsbPill(usbPill, usbDot, usbStatus, UsbBtDongleManager.STATE_CONNECTED);
                    updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                            controller.observeDiscovered().getValue(), searching[0], triggerDiscoveryRef[0]);
                });
            }
        };
        dongle.addListener(usbListener);

        final HfpBridgeController.StatusListener statusEventListener = event -> uiHandler.post(() -> {
            if (!dialogRef.isShowing() || event == null) {
                return;
            }
            if (event.message.contains("inquiry complete") || event.message.contains("inquiry canceled")) {
                searching[0] = false;
                uiHandler.removeCallbacks(searchTimeout);
                updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                        controller.observeDiscovered().getValue(), false, triggerDiscoveryRef[0]);
            }
        });
        controller.addStatusListener(statusEventListener);

        final Observer<HfpBridgeController.State> stateObserver = state -> {
            if (state == null || !dialogRef.isShowing()) {
                return;
            }
            renderLinkState(linkPill, linkDot, linkPillText, linkStatus, state);
            String mac = prefs.getBoundMac();
            if (mac.isEmpty() && !state.boundMac.isEmpty()) {
                mac = state.boundMac;
            }
            renderTargetMac(targetMacValue, mac);
            syncUnbindVisibility(unbindButton, prefs);
            if (state.message != null && state.message.contains("inquiry complete")) {
                searching[0] = false;
                uiHandler.removeCallbacks(searchTimeout);
                updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                        controller.observeDiscovered().getValue(), false, triggerDiscoveryRef[0]);
            }
        };
        controller.observeState().observeForever(stateObserver);

        final Observer<List<DiscoveredDevice>> discoveredObserver = devices -> {
            deviceList.removeAllViews();
            boolean empty = devices == null || devices.isEmpty();
            deviceEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
            if (empty) {
                searchState.setText(searching[0] ? "搜索中…" : "未发现设备");
                deviceEmpty.setText(searching[0]
                        ? "正在搜索附近蓝牙设备…" : "暂无设备，可点「重新搜索」");
                updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                        devices, searching[0], triggerDiscoveryRef[0]);
                return;
            }
            guideRow.setVisibility(View.GONE);
            uiHandler.removeCallbacks(searchTimeout);
            searchState.setText("已发现 " + devices.size() + " 台");
            String boundMac = prefs.getBoundMac();
            for (DiscoveredDevice device : devices) {
                deviceList.addView(inflateDeviceRow(
                        inflater, deviceList, device, boundMac, controller,
                        prefs, dialogRef, linkStatus, targetMacValue, unbindButton, renderDevicesRef[0]));
            }
        };
        renderDevicesRef[0] = () -> {
            if (dialogRef.isShowing()) {
                discoveredObserver.onChanged(controller.observeDiscovered().getValue());
            }
        };
        controller.observeDiscovered().observeForever(discoveredObserver);

        saveNameButton.setOnClickListener(v -> controller.applyLocalName(
                nameInput.getText().toString(),
                (success, message) -> {
                    if (dialogRef.isShowing()) {
                        linkStatus.setText(message);
                    }
                }));

        unbindButton.setOnClickListener(v -> controller.unbindPeer((success, message) -> {
            if (!dialogRef.isShowing()) {
                return;
            }
            linkStatus.setText(message);
            renderTargetMac(targetMacValue, "");
            syncUnbindVisibility(unbindButton, prefs);
            if (renderDevicesRef[0] != null) {
                renderDevicesRef[0].run();
            }
        }));

        discoverableButton.setOnClickListener(v -> {
            Intent intent = new Intent(context, BluetoothDiscoverableActivity.class);
            if (!(context instanceof android.app.Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            try {
                context.startActivity(intent);
                linkStatus.setText("适配器已可被搜索，请在目标手机的蓝牙列表中选择「"
                        + controller.getLocalName() + "」配对");
            } catch (Exception error) {
                linkStatus.setText("无法打开配对引导页，请在目标手机蓝牙列表中选择「"
                        + controller.getLocalName() + "」");
            }
        });

        searchButton.setOnClickListener(v -> triggerDiscoveryRef[0].run());

        closeButton.setOnClickListener(v -> dialogRef.dismiss());
        doneButton.setOnClickListener(v -> dialogRef.dismiss());
        dialog.setOnDismissListener(d -> {
            controller.removeStatusListener(statusEventListener);
            controller.observeState().removeObserver(stateObserver);
            controller.observeDiscovered().removeObserver(discoveredObserver);
            dongle.removeListener(usbListener);
            uiHandler.removeCallbacksAndMessages(null);
        });
        dialog.show();

        if (autoSearch) {
            triggerDiscoveryRef[0].run();
        } else {
            updateGuide(context, dongle, guideRow, guideText, guideAction, deviceEmpty,
                    controller.observeDiscovered().getValue(), false, triggerDiscoveryRef[0]);
        }
    }

    private static View inflateDeviceRow(LayoutInflater inflater, LinearLayout parent,
                                         DiscoveredDevice device, String boundMac,
                                         HfpBridgeController controller, SecurePrefsManager prefs,
                                         BottomSheetDialog dialogRef,
                                         TextView linkStatus, TextView targetMacValue,
                                         TextView unbindButton, Runnable refreshRows) {
        View row = inflater.inflate(R.layout.item_hfp_device, parent, false);
        TextView mac = row.findViewById(R.id.hfpDeviceMac);
        TextView name = row.findViewById(R.id.hfpDeviceName);
        TextView action = row.findViewById(R.id.hfpDeviceAction);

        mac.setText(device.mac);
        String label = device.name == null ? "" : device.name.trim();
        name.setText(label.isEmpty() ? "未广播名称" : label);

        boolean sameBound = !boundMac.isEmpty() && boundMac.equalsIgnoreCase(device.mac);
        action.setText(sameBound ? "已绑定" : "绑定此 MAC");
        action.setBackgroundResource(sameBound ? R.drawable.bg_chip_green : R.drawable.bg_chip_brand);
        action.setTextColor(parent.getContext().getColor(
                sameBound ? R.color.semantic_green : R.color.brand_primary));

        row.setOnClickListener(v -> {
            renderTargetMac(targetMacValue, device.mac);
            controller.bindDiscovered(device.mac, (success, message) -> {
                if (!dialogRef.isShowing()) {
                    return;
                }
                linkStatus.setText(message);
                if (success) {
                    renderTargetMac(targetMacValue, device.mac);
                    syncUnbindVisibility(unbindButton, prefs);
                    if (refreshRows != null) {
                        refreshRows.run();
                    }
                }
            });
        });
        return row;
    }

    private static void renderUsbPill(View pill, View dot, TextView text, int state) {
        Context context = pill.getContext();
        int bgRes;
        int colorRes;
        String label;
        switch (state) {
            case UsbBtDongleManager.STATE_CONNECTED:
                bgRes = R.drawable.bg_chip_green;
                colorRes = R.color.semantic_green;
                label = "USB：已就绪";
                break;
            case UsbBtDongleManager.STATE_DEVICE_FOUND:
            case UsbBtDongleManager.STATE_PERMISSION_REQUIRED:
                bgRes = R.drawable.bg_chip_amber;
                colorRes = R.color.semantic_amber;
                label = "USB：待授权";
                break;
            case UsbBtDongleManager.STATE_PERMISSION_DENIED:
                bgRes = R.drawable.bg_chip_danger;
                colorRes = R.color.semantic_danger;
                label = "USB：授权被拒";
                break;
            case UsbBtDongleManager.STATE_DETACHED:
                bgRes = R.drawable.bg_chip_danger;
                colorRes = R.color.semantic_danger;
                label = "USB：已拔出";
                break;
            default:
                bgRes = R.drawable.bg_chip_danger;
                colorRes = R.color.semantic_danger;
                label = "USB：未插入";
                break;
        }
        int color = context.getColor(colorRes);
        pill.setBackgroundResource(bgRes);
        dot.setBackgroundTintList(ColorStateList.valueOf(color));
        text.setTextColor(color);
        text.setText(label);
    }

    private static void renderLinkState(View pill, View dot, TextView pillText,
                                        TextView detailText, HfpBridgeController.State state) {
        Context context = pill.getContext();
        detailText.setText(describeStage(state));

        int bgRes;
        int colorRes;
        String shortLabel;
        if (state != null && state.hfpConnected) {
            bgRes = R.drawable.bg_chip_green;
            colorRes = R.color.semantic_green;
            shortLabel = "HFP：已连接";
        } else if (state != null && state.stage == HfpNativeEvent.Stage.ERROR) {
            bgRes = R.drawable.bg_chip_danger;
            colorRes = R.color.semantic_danger;
            shortLabel = "HFP：链路异常";
        } else if (state != null && state.searching()) {
            bgRes = R.drawable.bg_chip_brand;
            colorRes = R.color.brand_primary;
            shortLabel = "HFP：搜索中";
        } else if (state != null && state.connecting()) {
            bgRes = R.drawable.bg_chip_amber;
            colorRes = R.color.semantic_amber;
            shortLabel = "HFP：配对建链中";
        } else if (state != null && state.adapterReady()) {
            bgRes = R.drawable.bg_chip_amber;
            colorRes = R.color.semantic_amber;
            shortLabel = "HFP：待连接手机";
        } else {
            bgRes = R.drawable.bg_chip_neutral;
            colorRes = R.color.ink_secondary;
            shortLabel = "HFP：未连接";
        }
        int color = context.getColor(colorRes);
        pill.setBackgroundResource(bgRes);
        dot.setBackgroundTintList(ColorStateList.valueOf(color));
        pillText.setTextColor(color);
        pillText.setText(shortLabel);
    }

    private static String describeStage(HfpBridgeController.State state) {
        if (state == null) {
            return "未连接";
        }
        return state.linkText();
    }

    private static void syncUnbindVisibility(TextView unbindButton, SecurePrefsManager prefs) {
        unbindButton.setVisibility(prefs.getBoundMac().isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static void renderTargetMac(TextView view, String mac) {
        if (view == null) {
            return;
        }
        String normalized = mac == null ? "" : mac.trim().toUpperCase(Locale.US);
        boolean valid = normalized.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}");
        view.setText(valid ? normalized : "--:--:--:--:--:--");
        view.setTextColor(view.getContext().getColor(
                valid ? R.color.semantic_green : R.color.ink_muted));
    }

    private static void updateGuide(Context context, UsbBtDongleManager dongle, View guideRow,
                                    TextView guideText, TextView guideAction, TextView deviceEmpty,
                                    List<DiscoveredDevice> devices, boolean searching,
                                    Runnable onRetrySearch) {
        if (devices != null && !devices.isEmpty()) {
            guideRow.setVisibility(View.GONE);
            return;
        }
        if (searching) {
            guideRow.setVisibility(View.GONE);
            return;
        }
        int usbState = dongle.getState();
        if (usbState != UsbBtDongleManager.STATE_CONNECTED) {
            if (usbState == UsbBtDongleManager.STATE_PERMISSION_REQUIRED
                    || usbState == UsbBtDongleManager.STATE_PERMISSION_DENIED
                    || usbState == UsbBtDongleManager.STATE_DEVICE_FOUND) {
                guideText.setText("已检测到 USB 蓝牙适配器，请授予 USB 访问权限后继续");
                guideAction.setVisibility(View.VISIBLE);
                guideAction.setText("点击授权");
                guideAction.setOnClickListener(v -> dongle.requestPermissionForBestCandidate(null));
                if (deviceEmpty != null) {
                    deviceEmpty.setText("授予 USB 权限后自动开始搜索附近设备");
                }
            } else {
                guideText.setText("未检测到 USB 蓝牙适配器：请插入适配器，插入后会自动开始搜索");
                guideAction.setVisibility(View.GONE);
                if (deviceEmpty != null) {
                    deviceEmpty.setText("插入 USB 蓝牙适配器后自动搜索附近设备");
                }
            }
            guideRow.setVisibility(View.VISIBLE);
            return;
        }
        guideText.setText("适配器「" + HfpBridgeController.get(context).getLocalName()
                + "」已可被搜索：请到目标手机的蓝牙列表中选择它配对");
        guideAction.setVisibility(View.VISIBLE);
        guideAction.setText("重新搜索");
        guideAction.setOnClickListener(v -> {
            if (onRetrySearch != null) {
                onRetrySearch.run();
            }
        });
        guideRow.setVisibility(View.VISIBLE);
    }

    /** 供外部查询当前链路阶段名称。 */
    public static String stageName(int stage) {
        return HfpNativeEvent.Stage.name(stage);
    }
}
