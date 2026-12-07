#include "hfp_jni_internal.h"

#include <memory>
#include <string>
#include <vector>

namespace hfp_jni {

std::vector<uint8_t> toByteVector(JNIEnv* env, jbyteArray input) {
    if (input == nullptr) {
        return {};
    }
    const jsize size = env->GetArrayLength(input);
    std::vector<uint8_t> out(static_cast<size_t>(size));
    if (size > 0) {
        env->GetByteArrayRegion(input, 0, size, reinterpret_cast<jbyte*>(out.data()));
    }
    return out;
}

std::vector<int16_t> toShortVector(JNIEnv* env, jshortArray input) {
    if (input == nullptr) {
        return {};
    }
    const jsize size = env->GetArrayLength(input);
    std::vector<int16_t> out(static_cast<size_t>(size));
    if (size > 0) {
        env->GetShortArrayRegion(input, 0, size, reinterpret_cast<jshort*>(out.data()));
    }
    return out;
}

jbyteArray toJByteArray(JNIEnv* env, const std::vector<uint8_t>& input) {
    jbyteArray out = env->NewByteArray(static_cast<jsize>(input.size()));
    if (out == nullptr || input.empty()) {
        return out;
    }
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(input.size()),
                            reinterpret_cast<const jbyte*>(input.data()));
    return out;
}

jshortArray toJShortArray(JNIEnv* env, const std::vector<int16_t>& input) {
    jshortArray out = env->NewShortArray(static_cast<jsize>(input.size()));
    if (out == nullptr || input.empty()) {
        return out;
    }
    env->SetShortArrayRegion(out, 0, static_cast<jsize>(input.size()),
                             reinterpret_cast<const jshort*>(input.data()));
    return out;
}

jobject toNativeEventObject(JNIEnv* env, const hfp::NativeEvent& event) {
    jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
    if (clazz == nullptr) {
        return nullptr;
    }

    jmethodID ctor = env->GetMethodID(clazz, "<init>", "(III[BLjava/lang/String;)V");
    if (ctor == nullptr) {
        return nullptr;
    }

    jbyteArray payload = toJByteArray(env, event.payload);
    jstring message = env->NewStringUTF(event.message.c_str());

    jobject object = env->NewObject(
        clazz,
        ctor,
        static_cast<jint>(event.type),
        static_cast<jint>(event.stage),
        static_cast<jint>(event.code),
        payload,
        message
    );

    if (payload != nullptr) {
        env->DeleteLocalRef(payload);
    }
    if (message != nullptr) {
        env->DeleteLocalRef(message);
    }
    return object;
}

jobjectArray toNativeEventArray(JNIEnv* env, const std::vector<hfp::NativeEvent>& events) {
    jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
    if (clazz == nullptr) {
        return nullptr;
    }

    jobjectArray out = env->NewObjectArray(static_cast<jsize>(events.size()), clazz, nullptr);
    if (out == nullptr) {
        return nullptr;
    }

    for (size_t i = 0; i < events.size(); i++) {
        jobject obj = toNativeEventObject(env, events[i]);
        env->SetObjectArrayElement(out, static_cast<jsize>(i), obj);
        if (obj != nullptr) {
            env->DeleteLocalRef(obj);
        }
    }
    return out;
}

}  // namespace hfp_jni
