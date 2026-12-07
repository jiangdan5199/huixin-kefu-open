package com.huixin.outbound.hardware.hfp;

import static com.huixin.outbound.hardware.hfp.RawUsbConstants.SCO_DEFAULT_HCI_PACKET_BYTES;
import static com.huixin.outbound.hardware.hfp.RawUsbConstants.TAG;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;

import androidx.annotation.Nullable;

import com.huixin.outbound.util.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 命令 / ACL / SCO 接口与端点发现：枚举全部端点、按硬件验证过的评分规则挑选
 * 命令接口、ACL 批量端点、事件中断端点与首选等时端点对。
 */
final class RawUsbInterfaceSelector {

    private static final int CSR_VENDOR_ID = 0x0A12;
    private static final int CSR_PRODUCT_ID = 0x0001;

    private RawUsbInterfaceSelector() {
    }

    // ---------------- 端点选择 ----------------

    static RawUsbSelection selectRawUsbInterface(UsbDevice device) {
        List<EndpointWithInterface> interruptIns = new ArrayList<>();
        List<EndpointWithInterface> bulkIns = new ArrayList<>();
        List<EndpointWithInterface> bulkOuts = new ArrayList<>();
        List<EndpointWithInterface> isoIns = new ArrayList<>();
        List<EndpointWithInterface> isoOuts = new ArrayList<>();

        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            for (int epIndex = 0; epIndex < intf.getEndpointCount(); epIndex++) {
                UsbEndpoint ep = intf.getEndpoint(epIndex);
                boolean isIn = ep.getDirection() == UsbConstants.USB_DIR_IN;
                EndpointWithInterface candidate = new EndpointWithInterface(intf, ep);
                switch (ep.getType()) {
                    case UsbConstants.USB_ENDPOINT_XFER_BULK:
                        (isIn ? bulkIns : bulkOuts).add(candidate);
                        break;
                    case UsbConstants.USB_ENDPOINT_XFER_INT:
                        if (isIn) {
                            interruptIns.add(candidate);
                        }
                        break;
                    case UsbConstants.USB_ENDPOINT_XFER_ISOC:
                        (isIn ? isoIns : isoOuts).add(candidate);
                        break;
                    default:
                        break;
                }
            }
        }

        IsoEndpointPair preferredIsoPair = choosePreferredIsoPair(device, isoIns, isoOuts);
        if (!isoIns.isEmpty() || !isoOuts.isEmpty()) {
            logIsoCandidates(isoIns, isoOuts, preferredIsoPair);
        }

        if (!bulkOuts.isEmpty() && (!interruptIns.isEmpty() || !bulkIns.isEmpty())) {
            EndpointWithInterface preferredEvent = firstWirelessOrFirst(interruptIns);
            EndpointWithInterface preferredBulkIn = firstWirelessOrFirst(bulkIns);
            EndpointWithInterface preferredBulkOut = firstWirelessOrFirst(bulkOuts);

            List<UsbInterface> claimed = new ArrayList<>();
            Set<String> identities = new LinkedHashSet<>();
            if (preferredEvent != null) {
                addDistinctInterface(claimed, identities, preferredEvent.usbInterface);
            }
            if (preferredBulkIn != null) {
                addDistinctInterface(claimed, identities, preferredBulkIn.usbInterface);
            }
            addDistinctInterface(claimed, identities, preferredBulkOut.usbInterface);
            if (preferredIsoPair != null) {
                addDistinctInterface(claimed, identities, preferredIsoPair.usbInterface);
            }

            UsbInterface commandInterface = preferredEvent != null
                    ? preferredEvent.usbInterface : preferredBulkOut.usbInterface;
            if (preferredEvent != null) {
                for (UsbInterface intf : claimed) {
                    if (intf.getId() < commandInterface.getId()) {
                        commandInterface = intf;
                    }
                }
            }

            UsbEndpoint aclIn = preferredBulkIn != null
                    ? preferredBulkIn.endpoint
                    : (preferredEvent != null ? preferredEvent.endpoint : null);
            if (aclIn != null) {
                return new RawUsbSelection(commandInterface, claimed, aclIn, preferredBulkOut.endpoint,
                        preferredEvent == null ? null : preferredEvent.endpoint,
                        preferredIsoPair == null ? null : preferredIsoPair.usbInterface,
                        preferredIsoPair == null ? null : preferredIsoPair.inEndpoint,
                        preferredIsoPair == null ? null : preferredIsoPair.outEndpoint,
                        preferredEvent != null ? RawUsbProtocol.USB_HCI : RawUsbProtocol.H4_BULK);
            }
        }

        RawUsbSelection best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            UsbEndpoint bulkIn = null;
            UsbEndpoint bulkOut = null;
            UsbEndpoint interruptIn = null;
            for (int epIndex = 0; epIndex < intf.getEndpointCount(); epIndex++) {
                UsbEndpoint ep = intf.getEndpoint(epIndex);
                boolean isIn = ep.getDirection() == UsbConstants.USB_DIR_IN;
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (isIn && bulkIn == null) {
                        bulkIn = ep;
                    }
                    if (!isIn && bulkOut == null) {
                        bulkOut = ep;
                    }
                } else if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_INT && isIn && interruptIn == null) {
                    interruptIn = ep;
                }
            }

            UsbEndpoint dataIn = bulkIn != null ? bulkIn : interruptIn;
            if (bulkOut == null || dataIn == null) {
                continue;
            }

            boolean wireless = intf.getInterfaceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER;
            RawUsbProtocol protocol = wireless && interruptIn != null
                    ? RawUsbProtocol.USB_HCI : RawUsbProtocol.H4_BULK;

            int score = intf.getEndpointCount();
            if (wireless) {
                score += 80;
            }
            if (bulkIn != null) {
                score += 20;
            }
            if (interruptIn != null) {
                score += 10;
            }
            if (protocol == RawUsbProtocol.USB_HCI) {
                score += 40;
            }
            if (score > bestScore) {
                bestScore = score;
                best = new RawUsbSelection(intf, Collections.singletonList(intf), dataIn, bulkOut,
                        interruptIn, null, null, null, protocol);
            }
        }
        return best;
    }

    private static void logIsoCandidates(List<EndpointWithInterface> isoIns, List<EndpointWithInterface> isoOuts,
                                         IsoEndpointPair selected) {
        Map<String, EndpointWithInterface> inMap = new HashMap<>();
        for (EndpointWithInterface candidate : isoIns) {
            inMap.put(RawUsbLog.interfaceIdentity(candidate.usbInterface), candidate);
        }
        Map<String, EndpointWithInterface> outMap = new HashMap<>();
        for (EndpointWithInterface candidate : isoOuts) {
            outMap.put(RawUsbLog.interfaceIdentity(candidate.usbInterface), candidate);
        }
        Set<String> keys = new TreeSet<>(inMap.keySet());
        keys.addAll(outMap.keySet());

        StringBuilder summary = new StringBuilder();
        for (String key : keys) {
            EndpointWithInterface inCandidate = inMap.get(key);
            EndpointWithInterface outCandidate = outMap.get(key);
            UsbInterface intf = inCandidate != null ? inCandidate.usbInterface : outCandidate.usbInterface;
            if (summary.length() > 0) {
                summary.append(" | ");
            }
            summary.append("alt=").append(intf == null ? -1 : intf.getAlternateSetting())
                    .append(" in=").append(inCandidate == null ? -1 : inCandidate.endpoint.getMaxPacketSize())
                    .append(" out=").append(outCandidate == null ? -1 : outCandidate.endpoint.getMaxPacketSize());
        }
        Logger.i(TAG, "SCO isoc candidates " + summary);
        Logger.i(TAG, "SCO isoc selected alt=" + (selected == null ? -1 : selected.usbInterface.getAlternateSetting())
                + " in=" + (selected == null ? -1 : selected.inEndpoint.getMaxPacketSize())
                + " out=" + (selected == null ? -1 : selected.outEndpoint.getMaxPacketSize()));
    }

    @Nullable
    private static EndpointWithInterface firstWirelessOrFirst(List<EndpointWithInterface> candidates) {
        for (EndpointWithInterface candidate : candidates) {
            if (candidate.usbInterface.getInterfaceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER) {
                return candidate;
            }
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private static void addDistinctInterface(List<UsbInterface> target, Set<String> identities, UsbInterface intf) {
        if (identities.add(RawUsbLog.interfaceIdentity(intf))) {
            target.add(intf);
        }
    }

    @Nullable
    private static IsoEndpointPair choosePreferredIsoPair(UsbDevice device, List<EndpointWithInterface> isoIns,
                                                         List<EndpointWithInterface> isoOuts) {
        if (isoIns.isEmpty() || isoOuts.isEmpty()) {
            return null;
        }
        IsoEndpointPair bestPair = null;
        int bestScore = Integer.MIN_VALUE;
        for (EndpointWithInterface inCandidate : isoIns) {
            UsbInterface inInterface = inCandidate.usbInterface;
            String identity = RawUsbLog.interfaceIdentity(inInterface);
            EndpointWithInterface outCandidate = null;
            for (EndpointWithInterface candidate : isoOuts) {
                if (identity.equals(RawUsbLog.interfaceIdentity(candidate.usbInterface))) {
                    outCandidate = candidate;
                    break;
                }
            }
            if (outCandidate == null) {
                continue;
            }
            // 跳过被禁用的 alt（常见于 alt0），它们的等时包长度为 0。
            if (inCandidate.endpoint.getMaxPacketSize() <= 0 || outCandidate.endpoint.getMaxPacketSize() <= 0) {
                continue;
            }
            int score = scoreIsoPair(device, inInterface, inCandidate.endpoint, outCandidate.endpoint);
            if (score > bestScore) {
                bestScore = score;
                bestPair = new IsoEndpointPair(inInterface, inCandidate.endpoint, outCandidate.endpoint);
            }
        }
        return bestPair;
    }

    static int scoreIsoPair(UsbDevice device, UsbInterface usbInterface,
                            UsbEndpoint inEndpoint, UsbEndpoint outEndpoint) {
        boolean isCsrDongle = device.getVendorId() == CSR_VENDOR_ID && device.getProductId() == CSR_PRODUCT_ID;
        int minPacketSize = Math.min(inEndpoint.getMaxPacketSize(), outEndpoint.getMaxPacketSize());
        int maxPacketSize = Math.max(inEndpoint.getMaxPacketSize(), outEndpoint.getMaxPacketSize());

        int score = minPacketSize * 8 + maxPacketSize * 2;
        if (usbInterface.getInterfaceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER) {
            score += 500;
        }
        int alt = usbInterface.getAlternateSetting();
        if (isCsrDongle) {
            if (minPacketSize >= SCO_DEFAULT_HCI_PACKET_BYTES) {
                score += 800;
            }
            score += alt;
        } else if (alt > 0) {
            score += alt * 8;
        }
        return score;
    }

    @Nullable
    static UsbInterface findInterfaceByIdAndAlt(UsbDevice device, int interfaceId, int alt) {
        for (int index = 0; index < device.getInterfaceCount(); index++) {
            UsbInterface intf = device.getInterface(index);
            if (intf.getId() == interfaceId && intf.getAlternateSetting() == alt) {
                return intf;
            }
        }
        return null;
    }

    /** 返回 {IN, OUT} 等时端点对；任一缺失或包长度为 0 时返回 null。 */
    @Nullable
    static UsbEndpoint[] findIsoEndpoints(UsbInterface usbInterface) {
        UsbEndpoint inEndpoint = null;
        UsbEndpoint outEndpoint = null;
        for (int epIndex = 0; epIndex < usbInterface.getEndpointCount(); epIndex++) {
            UsbEndpoint endpoint = usbInterface.getEndpoint(epIndex);
            if (endpoint.getType() != UsbConstants.USB_ENDPOINT_XFER_ISOC) {
                continue;
            }
            if (endpoint.getDirection() == UsbConstants.USB_DIR_IN && inEndpoint == null) {
                inEndpoint = endpoint;
            } else if (endpoint.getDirection() == UsbConstants.USB_DIR_OUT && outEndpoint == null) {
                outEndpoint = endpoint;
            }
        }
        if (inEndpoint == null || outEndpoint == null
                || inEndpoint.getMaxPacketSize() <= 0 || outEndpoint.getMaxPacketSize() <= 0) {
            return null;
        }
        return new UsbEndpoint[]{inEndpoint, outEndpoint};
    }

    // ---------------- 内部数据结构 ----------------

    private static final class EndpointWithInterface {
        final UsbInterface usbInterface;
        final UsbEndpoint endpoint;

        EndpointWithInterface(UsbInterface usbInterface, UsbEndpoint endpoint) {
            this.usbInterface = usbInterface;
            this.endpoint = endpoint;
        }
    }

    private static final class IsoEndpointPair {
        final UsbInterface usbInterface;
        final UsbEndpoint inEndpoint;
        final UsbEndpoint outEndpoint;

        IsoEndpointPair(UsbInterface usbInterface, UsbEndpoint inEndpoint, UsbEndpoint outEndpoint) {
            this.usbInterface = usbInterface;
            this.inEndpoint = inEndpoint;
            this.outEndpoint = outEndpoint;
        }
    }
}
