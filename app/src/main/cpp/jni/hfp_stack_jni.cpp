#include <jni.h>

#include <memory>
#include <string>
#include <vector>

#include "hfp_stack_engine.h"
#include "hfp_jni_internal.h"

using namespace hfp_jni;

extern "C" JNIEXPORT jlong JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeCreate(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    auto* engine = new hfp::HfpStackEngine();
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT void JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeDestroy(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    delete engine;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeOnUsbTransportReady(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jint fileDescriptor,
    jint vendorId,
    jint productId
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    std::vector<hfp::NativeEvent> events = engine->onUsbTransportReady(
        static_cast<int>(fileDescriptor),
        static_cast<int>(vendorId),
        static_cast<int>(productId)
    );
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT void JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeOnUsbTransportDisconnected(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine != nullptr) {
        engine->onUsbTransportDisconnected();
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeUpdateNativeScoTransport(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jint fileDescriptor,
    jint interfaceNumber,
    jint alternateSetting,
    jint inEndpointAddress,
    jint outEndpointAddress,
    jint inMaxPacketSize,
    jint outMaxPacketSize
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    std::vector<hfp::NativeEvent> events = engine->updateNativeScoTransport(
        static_cast<int>(fileDescriptor),
        static_cast<int>(interfaceNumber),
        static_cast<int>(alternateSetting),
        static_cast<uint8_t>(inEndpointAddress & 0xFF),
        static_cast<uint8_t>(outEndpointAddress & 0xFF),
        static_cast<int>(inMaxPacketSize),
        static_cast<int>(outMaxPacketSize)
    );
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeStopNativeScoTransport(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jstring reason
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    const char* reasonChars = reason == nullptr ? nullptr : env->GetStringUTFChars(reason, nullptr);
    const std::string reasonText = reasonChars == nullptr ? std::string("unspecified") : std::string(reasonChars);
    if (reasonChars != nullptr) {
        env->ReleaseStringUTFChars(reason, reasonChars);
    }

    std::vector<hfp::NativeEvent> events = engine->stopNativeScoTransport(reasonText);
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT void JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeSetScoTransportPayloadLimit(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle,
    jint payloadBytes
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        return;
    }

    engine->setScoTransportPayloadLimit(static_cast<size_t>(std::max<jint>(payloadBytes, 0)));
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeSetRealtekFirmware(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jbyteArray firmware,
    jbyteArray config
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    std::vector<uint8_t> fw = toByteVector(env, firmware);
    std::vector<uint8_t> cfg = toByteVector(env, config);
    std::vector<hfp::NativeEvent> events = engine->setRealtekFirmware(fw, cfg);
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeStartDiscovery(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    std::vector<hfp::NativeEvent> events = engine->startDiscovery();
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeSetPeerConfig(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jstring mac,
    jstring pinCode
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    const char* macChars = env->GetStringUTFChars(mac, nullptr);
    const char* pinChars = env->GetStringUTFChars(pinCode, nullptr);

    std::vector<hfp::NativeEvent> events = engine->setPeerConfig(
        macChars == nullptr ? "" : std::string(macChars),
        pinChars == nullptr ? "" : std::string(pinChars)
    );

    if (macChars != nullptr) {
        env->ReleaseStringUTFChars(mac, macChars);
    }
    if (pinChars != nullptr) {
        env->ReleaseStringUTFChars(pinCode, pinChars);
    }

    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeClearPeerConfig(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    std::vector<hfp::NativeEvent> events = engine->clearPeerConfig();
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeSetLocalName(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jstring localName
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    const char* nameChars = localName == nullptr ? nullptr : env->GetStringUTFChars(localName, nullptr);
    std::vector<hfp::NativeEvent> events = engine->setLocalName(
        nameChars == nullptr ? "" : std::string(nameChars)
    );

    if (nameChars != nullptr) {
        env->ReleaseStringUTFChars(localName, nameChars);
    }

    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeFeedIncoming(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jbyteArray chunk,
    jlong nowMs
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    std::vector<uint8_t> bytes = toByteVector(env, chunk);
    std::vector<hfp::NativeEvent> events = engine->feedIncoming(bytes, static_cast<int64_t>(nowMs));
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeTick(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jlong nowMs
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    std::vector<hfp::NativeEvent> events = engine->tick(static_cast<int64_t>(nowMs));
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeSendAtCommand(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jstring command
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    const char* cmdChars = command == nullptr ? nullptr : env->GetStringUTFChars(command, nullptr);
    std::vector<hfp::NativeEvent> events = engine->sendHfpAtCommand(
        cmdChars == nullptr ? "" : std::string(cmdChars)
    );

    if (cmdChars != nullptr) {
        env->ReleaseStringUTFChars(command, cmdChars);
    }

    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeForceControlLinkReconnect(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jstring reason
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    const char* reasonChars = reason == nullptr ? nullptr : env->GetStringUTFChars(reason, nullptr);
    std::vector<hfp::NativeEvent> events = engine->forceControlLinkReconnect(
        reasonChars == nullptr ? "" : std::string(reasonChars)
    );

    if (reasonChars != nullptr) {
        env->ReleaseStringUTFChars(reason, reasonChars);
    }

    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeForceScoReconnect(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jstring reason
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    const char* reasonChars = reason == nullptr ? nullptr : env->GetStringUTFChars(reason, nullptr);
    std::vector<hfp::NativeEvent> events = engine->forceScoReconnect(
        reasonChars == nullptr ? "" : std::string(reasonChars)
    );

    if (reasonChars != nullptr) {
        env->ReleaseStringUTFChars(reason, reasonChars);
    }

    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeInjectScoAudio(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jbyteArray audioChunk
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
        return env->NewObjectArray(0, clazz, nullptr);
    }

    std::vector<uint8_t> chunk = toByteVector(env, audioChunk);
    std::vector<hfp::NativeEvent> events = engine->injectScoAudio(chunk);
    return toNativeEventArray(env, events);
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_huixin_outbound_hardware_hfp_NativeHfpStackBridge_nativeMixAudio(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jshortArray callPcm,
    jshortArray aiPcm,
    jfloat aiGain
) {
    auto* engine = reinterpret_cast<hfp::HfpStackEngine*>(handle);
    if (engine == nullptr) {
        return callPcm;
    }

    std::vector<int16_t> call = toShortVector(env, callPcm);
    std::vector<int16_t> ai = toShortVector(env, aiPcm);
    std::vector<int16_t> mixed = engine->mixAudio(call, ai, static_cast<float>(aiGain));
    return toJShortArray(env, mixed);
}