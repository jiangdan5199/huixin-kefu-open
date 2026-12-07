package com.huixin.outbound.hardware.hfp;

/** 搜索到的一台蓝牙设备（MAC + 广播名）。 */
public final class DiscoveredDevice {

    public final String mac;
    public final String name;

    public DiscoveredDevice(String mac, String name) {
        this.mac = mac == null ? "" : mac;
        this.name = name == null ? "" : name;
    }

    /** 展示名：优先广播名，否则回退 MAC。 */
    public String displayName() {
        return name.isEmpty() ? mac : name;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DiscoveredDevice && mac.equals(((DiscoveredDevice) other).mac);
    }

    @Override
    public int hashCode() {
        return mac.hashCode();
    }
}
