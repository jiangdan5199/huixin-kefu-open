package com.huixin.outbound.hardware.hfp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 原生 HFP 协议栈 JNI 桥接。
 *
 * <p>所有方法加锁串行调用：原生引擎内部持有链路状态与 SCO 队列，不允许并发进入。
 */
public class NativeHfpStackBridge {

    private static final String LIB_NAME = "huixin_hfp";

    private long nativeHandle;

    public NativeHfpStackBridge() {
        nativeHandle = nativeCreate();
    }

    public synchronized List<HfpNativeEvent> onUsbTransportReady(int fileDescriptor, int vendorId, int productId) {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeOnUsbTransportReady(nativeHandle, fileDescriptor, vendorId, productId));
    }

    public synchronized void onUsbTransportDisconnected() {
        if (nativeHandle == 0L) {
            return;
        }
        nativeOnUsbTransportDisconnected(nativeHandle);
    }

    public synchronized List<HfpNativeEvent> updateNativeScoTransport(
            int fileDescriptor,
            int interfaceNumber,
            int alternateSetting,
            int inEndpointAddress,
            int outEndpointAddress,
            int inMaxPacketSize,
            int outMaxPacketSize) {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeUpdateNativeScoTransport(
                nativeHandle,
                fileDescriptor,
                interfaceNumber,
                alternateSetting,
                inEndpointAddress,
                outEndpointAddress,
                inMaxPacketSize,
                outMaxPacketSize));
    }

    public synchronized List<HfpNativeEvent> stopNativeScoTransport(String reason) {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeStopNativeScoTransport(nativeHandle, reason == null ? "unspecified" : reason));
    }

    public synchronized void setScoTransportPayloadLimit(int payloadBytes) {
        if (nativeHandle == 0L) {
            return;
        }
        nativeSetScoTransportPayloadLimit(nativeHandle, payloadBytes);
    }

    public synchronized List<HfpNativeEvent> setRealtekFirmware(byte[] firmware, byte[] config) {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeSetRealtekFirmware(
                nativeHandle,
                firmware == null ? new byte[0] : firmware,
                config == null ? new byte[0] : config));
    }

    public synchronized List<HfpNativeEvent> startDiscovery() {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeStartDiscovery(nativeHandle));
    }

    public synchronized List<HfpNativeEvent> setPeerConfig(String mac, String pinCode) {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeSetPeerConfig(
                nativeHandle,
                mac == null ? "" : mac,
                pinCode == null ? "" : pinCode));
    }

    public synchronized List<HfpNativeEvent> clearPeerConfig() {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeClearPeerConfig(nativeHandle));
    }

    public synchronized List<HfpNativeEvent> setLocalName(String localName) {
        if (nativeHandle == 0L || localName == null || localName.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return toList(nativeSetLocalName(nativeHandle, localName));
    }

    public synchronized List<HfpNativeEvent> feedIncoming(byte[] chunk, long nowMs) {
        if (nativeHandle == 0L || chunk == null || chunk.length == 0) {
            return Collections.emptyList();
        }
        return toList(nativeFeedIncoming(nativeHandle, chunk, nowMs));
    }

    public synchronized List<HfpNativeEvent> tick(long nowMs) {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeTick(nativeHandle, nowMs));
    }

    public synchronized short[] mixAudio(short[] callPcm, short[] aiPcm, float aiGain) {
        if (nativeHandle == 0L) {
            return callPcm;
        }
        return nativeMixAudio(
                nativeHandle,
                callPcm == null ? new short[0] : callPcm,
                aiPcm == null ? new short[0] : aiPcm,
                aiGain);
    }

    public synchronized List<HfpNativeEvent> sendAtCommand(String command) {
        if (nativeHandle == 0L || command == null || command.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return toList(nativeSendAtCommand(nativeHandle, command));
    }

    public synchronized List<HfpNativeEvent> forceControlLinkReconnect(String reason) {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeForceControlLinkReconnect(nativeHandle, reason == null ? "" : reason));
    }

    public synchronized List<HfpNativeEvent> forceScoReconnect(String reason) {
        if (nativeHandle == 0L) {
            return Collections.emptyList();
        }
        return toList(nativeForceScoReconnect(nativeHandle, reason == null ? "" : reason));
    }

    public synchronized List<HfpNativeEvent> injectScoAudio(byte[] audioChunk) {
        if (nativeHandle == 0L || audioChunk == null || audioChunk.length == 0) {
            return Collections.emptyList();
        }
        return toList(nativeInjectScoAudio(nativeHandle, audioChunk));
    }

    public synchronized void close() {
        if (nativeHandle == 0L) {
            return;
        }
        nativeDestroy(nativeHandle);
        nativeHandle = 0L;
    }

    private static List<HfpNativeEvent> toList(HfpNativeEvent[] events) {
        if (events == null || events.length == 0) {
            return Collections.emptyList();
        }
        return new ArrayList<>(Arrays.asList(events));
    }

    // 注意：原生侧按实例方法（jobject thiz）导出符号，因此这里必须是实例方法，不可声明为 static。
    private native long nativeCreate();

    private native void nativeDestroy(long handle);

    private native HfpNativeEvent[] nativeOnUsbTransportReady(
            long handle, int fileDescriptor, int vendorId, int productId);

    private native void nativeOnUsbTransportDisconnected(long handle);

    private native HfpNativeEvent[] nativeUpdateNativeScoTransport(
            long handle,
            int fileDescriptor,
            int interfaceNumber,
            int alternateSetting,
            int inEndpointAddress,
            int outEndpointAddress,
            int inMaxPacketSize,
            int outMaxPacketSize);

    private native HfpNativeEvent[] nativeStopNativeScoTransport(long handle, String reason);

    private native void nativeSetScoTransportPayloadLimit(long handle, int payloadBytes);

    private native HfpNativeEvent[] nativeSetRealtekFirmware(
            long handle, byte[] firmware, byte[] config);

    private native HfpNativeEvent[] nativeStartDiscovery(long handle);

    private native HfpNativeEvent[] nativeSetPeerConfig(long handle, String mac, String pinCode);

    private native HfpNativeEvent[] nativeClearPeerConfig(long handle);

    private native HfpNativeEvent[] nativeSetLocalName(long handle, String localName);

    private native HfpNativeEvent[] nativeFeedIncoming(long handle, byte[] chunk, long nowMs);

    private native HfpNativeEvent[] nativeTick(long handle, long nowMs);

    private native short[] nativeMixAudio(long handle, short[] callPcm, short[] aiPcm, float aiGain);

    private native HfpNativeEvent[] nativeSendAtCommand(long handle, String command);

    private native HfpNativeEvent[] nativeForceControlLinkReconnect(long handle, String reason);

    private native HfpNativeEvent[] nativeForceScoReconnect(long handle, String reason);

    private native HfpNativeEvent[] nativeInjectScoAudio(long handle, byte[] audioChunk);

    static {
        System.loadLibrary(LIB_NAME);
    }
}
