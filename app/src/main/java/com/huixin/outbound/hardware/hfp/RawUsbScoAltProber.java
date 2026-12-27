package com.huixin.outbound.hardware.hfp;

import static com.huixin.outbound.hardware.hfp.RawUsbConstants.SCO_DEFAULT_HCI_PACKET_BYTES;
import static com.huixin.outbound.hardware.hfp.RawUsbConstants.TAG;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

import androidx.annotation.Nullable;

import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * SCO alt 探测：候选打分、启动探测顺序、应用 alt 设置与写失败时的轮换降级。
 */
final class RawUsbScoAltProber {

    private static final int SCO_PREFERRED_START_ALT = 2;

    private final RawUsbTransport transport;

    RawUsbScoAltProber(RawUsbTransport transport) {
        this.transport = transport;
    }

    // ---------------- SCO alt 探测 ----------------

    List<Integer> buildScoAltProbeOrder(UsbDevice device, Integer scoInterfaceId) {
        if (scoInterfaceId == null) {
            return Collections.emptyList();
        }
        List<int[]> strictCandidates = collectScoAltCandidates(device, scoInterfaceId, true);
        if (!strictCandidates.isEmpty()) {
            return prioritizeScoAltCandidates(strictCandidates, scoInterfaceId);
        }
        return prioritizeScoAltCandidates(collectScoAltCandidates(device, scoInterfaceId, false), scoInterfaceId);
    }

    /** 收集 {alt, score} 候选并按分数降序排列（稳定排序，分数相同保持枚举顺序）。 */
    private List<int[]> collectScoAltCandidates(UsbDevice device, int scoInterfaceId, boolean strict) {
        List<int[]> scored = new ArrayList<>();
        for (int index = 0; index < device.getInterfaceCount(); index++) {
            UsbInterface intf = device.getInterface(index);
            if (intf.getId() != scoInterfaceId) {
                continue;
            }
            UsbEndpoint[] endpoints = RawUsbInterfaceSelector.findIsoEndpoints(intf);
            if (endpoints == null) {
                continue;
            }
            if (strict && transport.rawProtocol == RawUsbProtocol.USB_HCI
                    && Math.min(endpoints[0].getMaxPacketSize(), endpoints[1].getMaxPacketSize())
                    < SCO_DEFAULT_HCI_PACKET_BYTES) {
                continue;
            }
            scored.add(new int[]{intf.getAlternateSetting(),
                    RawUsbInterfaceSelector.scoreIsoPair(device, intf, endpoints[0], endpoints[1])});
        }
        scored.sort((left, right) -> Integer.compare(right[1], left[1]));
        return scored;
    }

    private List<Integer> prioritizeScoAltCandidates(List<int[]> scoredCandidates, int scoInterfaceId) {
        List<Integer> candidates = new ArrayList<>();
        for (int[] candidate : scoredCandidates) {
            if (!candidates.contains(candidate[0])) {
                candidates.add(candidate[0]);
            }
        }
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        Integer rememberedAlt = transport.stableScoAltByInterface.get(scoInterfaceId);
        if (rememberedAlt != null && (!candidates.contains(rememberedAlt) || rememberedAlt <= 1)) {
            rememberedAlt = null;
        }

        // 启动探测锚定 AIT2；记住的 alt 只作为次选回退。
        int preferredStartAlt = candidates.get(0);
        int bestDistance = Integer.MAX_VALUE;
        for (Integer candidate : candidates) {
            int distance = Math.abs(candidate - SCO_PREFERRED_START_ALT);
            if (distance < bestDistance) {
                bestDistance = distance;
                preferredStartAlt = candidate;
            }
        }
        for (Integer candidate : candidates) {
            if (candidate == SCO_PREFERRED_START_ALT) {
                preferredStartAlt = SCO_PREFERRED_START_ALT;
                break;
            }
        }

        final int anchor = preferredStartAlt;
        final Integer remembered = rememberedAlt;
        List<Integer> rest = new ArrayList<>();
        for (Integer candidate : candidates) {
            if (candidate != anchor && (remembered == null || !candidate.equals(remembered))) {
                rest.add(candidate);
            }
        }
        rest.sort((left, right) -> {
            int leftPenalty = left <= 1 ? 1 : 0;
            int rightPenalty = right <= 1 ? 1 : 0;
            if (leftPenalty != rightPenalty) {
                return Integer.compare(leftPenalty, rightPenalty);
            }
            int leftDistance = Math.abs(left - anchor);
            int rightDistance = Math.abs(right - anchor);
            return leftDistance != rightDistance ? Integer.compare(leftDistance, rightDistance) : Integer.compare(left, right);
        });

        List<Integer> ordered = new ArrayList<>();
        ordered.add(anchor);
        if (remembered != null && remembered != anchor) {
            ordered.add(remembered);
        }
        ordered.addAll(rest);
        if (remembered != null && remembered != anchor) {
            Logger.i(TAG, "prefer SCO startup alt=" + anchor + " keep remembered fallback iface=" + scoInterfaceId
                    + " alt=" + remembered + " order=" + RawUsbLog.joinAlts(ordered));
        }
        return ordered;
    }

    boolean applyScoAltSetting(UsbDeviceConnection connection, UsbDevice device,
                               int scoInterfaceId, int targetAlt) {
        UsbInterface targetInterface = RawUsbInterfaceSelector.findInterfaceByIdAndAlt(device, scoInterfaceId, targetAlt);
        if (targetInterface == null) {
            return false;
        }
        UsbEndpoint[] targetEndpoints = RawUsbInterfaceSelector.findIsoEndpoints(targetInterface);
        if (targetEndpoints == null) {
            return false;
        }
        transport.stopNativeScoBeforeAltChangeLocked("switch_sco_alt_" + targetAlt);
        if (targetAlt > 0) {
            UsbInterface baseAlt0 = RawUsbInterfaceSelector.findInterfaceByIdAndAlt(device, scoInterfaceId, 0);
            if (baseAlt0 != null) {
                connection.setInterface(baseAlt0);
            }
        }
        if (!connection.setInterface(targetInterface)) {
            return false;
        }

        transport.isoSlots.closeIsoSlots();
        transport.rawScoInterface = targetInterface;
        transport.rawScoInEndpoint = targetEndpoints[0];
        transport.rawScoOutEndpoint = targetEndpoints[1];
        transport.scoAltHardwareApplied = targetInterface.getAlternateSetting() > 0;
        transport.publishScoPayloadCapacityHint();
        transport.publishScoTransportConfig();

        Logger.i(TAG, "set SCO alt iface=" + targetInterface.getId() + " alt=" + targetInterface.getAlternateSetting()
                + " mpsIn=" + targetEndpoints[0].getMaxPacketSize()
                + " mpsOut=" + targetEndpoints[1].getMaxPacketSize());
        transport.logScoEndpointBinding("set SCO alt setting");
        return true;
    }

    /** 重新下发 alt0 → currentAlt 并重启原生 SCO 传输，恢复挂死在空帧上的等时通道。 */
    boolean reapplyCurrentScoAltLocked(String reason) {
        if (transport.transportMode != TransportMode.RAW_USB || transport.rawProtocol != RawUsbProtocol.USB_HCI) {
            return false;
        }
        UsbDevice device = transport.currentDevice;
        UsbDeviceConnection connection = transport.currentConnection;
        UsbInterface currentScoInterface = transport.rawScoInterface;
        if (device == null || connection == null || currentScoInterface == null) {
            return false;
        }
        int scoInterfaceId = currentScoInterface.getId();
        int currentAlt = currentScoInterface.getAlternateSetting();
        if (applyScoAltSetting(connection, device, scoInterfaceId, currentAlt)) {
            transport.writer.clearScoIsoFailureState();
            transport.reader.clearScoPending();
            Logger.w(TAG, "SCO alt reapplied iface=" + scoInterfaceId + " alt=" + currentAlt + " reason=" + reason);
            return true;
        }
        return false;
    }

    /** 写失败时轮换到探测顺序里的下一个 alt；成功返回新 alt，无候选返回 null。 */
    @Nullable
    Integer probeNextScoAltLocked(String reason) {
        if (transport.transportMode != TransportMode.RAW_USB || transport.rawProtocol != RawUsbProtocol.USB_HCI) {
            return null;
        }
        UsbDevice device = transport.currentDevice;
        UsbDeviceConnection connection = transport.currentConnection;
        UsbInterface currentScoInterface = transport.rawScoInterface;
        if (device == null || connection == null || currentScoInterface == null) {
            return null;
        }
        int scoInterfaceId = currentScoInterface.getId();
        int currentAlt = currentScoInterface.getAlternateSetting();

        List<Integer> probeOrder = transport.rawScoProbeOrder;
        if (probeOrder.isEmpty() || !probeOrder.contains(currentAlt)) {
            probeOrder = buildScoAltProbeOrder(device, scoInterfaceId);
            transport.rawScoProbeOrder = probeOrder;
        }
        if (probeOrder.size() <= 1) {
            return null;
        }

        int currentIndex = Math.max(0, probeOrder.indexOf(currentAlt));
        for (int step = 1; step <= probeOrder.size(); step++) {
            int candidateAlt = probeOrder.get((currentIndex + step) % probeOrder.size());
            if (candidateAlt == currentAlt) {
                continue;
            }
            if (applyScoAltSetting(connection, device, scoInterfaceId, candidateAlt)) {
                transport.writer.clearScoIsoFailureState();
                transport.reader.clearScoPending();
                Logger.w(TAG, "SCO alt probe switched " + currentAlt + "->" + candidateAlt + " reason=" + reason);
                return candidateAlt;
            }
        }
        Logger.w(TAG, "SCO alt probe switch failed current=" + currentAlt
                + " order=" + RawUsbLog.joinAlts(probeOrder) + " reason=" + reason);
        return null;
    }
}
