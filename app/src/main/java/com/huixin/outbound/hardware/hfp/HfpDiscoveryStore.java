package com.huixin.outbound.hardware.hfp;

import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.huixin.outbound.util.Logger;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 蓝牙周边扫描候选与主动连入设备管理：解析原生 Inquiry 结果与来连 MAC，剔除本机自身与非法地址。
 */
final class HfpDiscoveryStore {

    private static final String TAG = "HfpDiscovery";

    private final HfpLocalDeviceFilter deviceFilter;
    private final MutableLiveData<List<DiscoveredDevice>> discoveredLiveData =
            new MutableLiveData<>(new ArrayList<>());

    HfpDiscoveryStore(HfpLocalDeviceFilter deviceFilter) {
        this.deviceFilter = deviceFilter;
    }

    LiveData<List<DiscoveredDevice>> observeDiscovered() {
        return discoveredLiveData;
    }

    void clearDiscovered() {
        publish(new ArrayList<>());
    }

    /** 把「主动连进来的手机」当作候选目标加入列表，供用户确认绑定。 */
    void offerPeerAsCandidate(String macRaw) {
        String mac = macRaw == null ? "" : macRaw.trim().toUpperCase(Locale.US);
        if (!HfpLocalDeviceFilter.isBindableMac(mac)) {
            return;
        }
        List<DiscoveredDevice> current = discoveredLiveData.getValue();
        List<DiscoveredDevice> next = current == null ? new ArrayList<>() : new ArrayList<>(current);
        DiscoveredDevice device = new DiscoveredDevice(mac, "");
        if (next.contains(device)) {
            return;
        }
        next.add(device);
        Logger.i(TAG, "incoming peer offered as candidate mac=" + mac);
        publish(next);
    }

    /** 原生搜索结果：payload 为 UTF-8 的「MAC」或「MAC|广播名」。 */
    void onDeviceFound(HfpNativeEvent event) {
        if (event == null || event.payload == null) {
            return;
        }
        String payload = new String(event.payload, StandardCharsets.UTF_8).trim();
        if (payload.isEmpty()) {
            return;
        }
        int separator = payload.indexOf('|');
        String mac = separator > 0 ? payload.substring(0, separator) : payload;
        String name = separator > 0 ? payload.substring(separator + 1) : "";
        mac = mac.trim().toUpperCase(Locale.US);
        name = name.trim();
        if (!HfpLocalDeviceFilter.isBindableMac(mac)) {
            Logger.w(TAG, "ignore invalid inquiry result mac=" + mac + " name=" + name);
            return;
        }
        List<DiscoveredDevice> current = discoveredLiveData.getValue();
        List<DiscoveredDevice> next = current == null ? new ArrayList<>() : new ArrayList<>(current);
        DiscoveredDevice device = new DiscoveredDevice(mac, name);
        if (!next.contains(device)) {
            next.add(device);
            Logger.i(TAG, "discovered device mac=" + mac + " name=" + (name.isEmpty() ? "<none>" : name));
        } else if (!name.isEmpty()) {
            next.remove(device);
            next.add(device);
        }
        publish(next);
    }

    private void publish(List<DiscoveredDevice> next) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            discoveredLiveData.setValue(next);
        } else {
            discoveredLiveData.postValue(next);
        }
    }
}
