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

namespace {

// 将可能含 4 字节 UTF-8（如蓝牙设备名中的 Emoji）或畸形字节序列的 std::string 安全转为 UTF-16 jstring，
// 避免 CheckJNI 下 env->NewStringUTF 因非 Modified UTF-8 而直接 abort。
jstring utf8ToJString(JNIEnv* env, const std::string& input) {
    if (input.empty()) {
        return env->NewString(reinterpret_cast<const jchar*>(u""), 0);
    }
    std::vector<jchar> utf16;
    utf16.reserve(input.size());
    const auto* bytes = reinterpret_cast<const uint8_t*>(input.data());
    const size_t len = input.size();
    size_t i = 0;
    while (i < len) {
        const uint8_t b0 = bytes[i];
        uint32_t cp = 0xFFFD;
        if (b0 < 0x80) {
            cp = b0;
            i += 1;
        } else if ((b0 & 0xE0) == 0xC0) {
            if (i + 1 < len && (bytes[i + 1] & 0xC0) == 0x80) {
                uint32_t decoded = ((b0 & 0x1Fu) << 6) | (bytes[i + 1] & 0x3Fu);
                if (decoded >= 0x80) {
                    cp = decoded;
                    i += 2;
                } else {
                    i += 1;
                }
            } else {
                i += 1;
            }
        } else if ((b0 & 0xF0) == 0xE0) {
            if (i + 2 < len && (bytes[i + 1] & 0xC0) == 0x80 && (bytes[i + 2] & 0xC0) == 0x80) {
                uint32_t decoded = ((b0 & 0x0Fu) << 12)
                        | ((bytes[i + 1] & 0x3Fu) << 6)
                        | (bytes[i + 2] & 0x3Fu);
                if (decoded >= 0x800 && !(decoded >= 0xD800 && decoded <= 0xDFFF)) {
                    cp = decoded;
                    i += 3;
                } else {
                    i += 1;
                }
            } else {
                i += 1;
            }
        } else if ((b0 & 0xF8) == 0xF0) {
            if (i + 3 < len && (bytes[i + 1] & 0xC0) == 0x80
                    && (bytes[i + 2] & 0xC0) == 0x80 && (bytes[i + 3] & 0xC0) == 0x80) {
                uint32_t decoded = ((b0 & 0x07u) << 18)
                        | ((bytes[i + 1] & 0x3Fu) << 12)
                        | ((bytes[i + 2] & 0x3Fu) << 6)
                        | (bytes[i + 3] & 0x3Fu);
                if (decoded >= 0x10000 && decoded <= 0x10FFFF) {
                    cp = decoded;
                    i += 4;
                } else {
                    i += 1;
                }
            } else {
                i += 1;
            }
        } else {
            i += 1;
        }
        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        }
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

}  // namespace

jobject toNativeEventObject(JNIEnv* env, const hfp::NativeEvent& event) {
    jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
    if (clazz == nullptr) {
        return nullptr;
    }

    jmethodID ctor = env->GetMethodID(clazz, "<init>", "(III[BLjava/lang/String;)V");
    if (ctor == nullptr) {
        env->DeleteLocalRef(clazz);
        return nullptr;
    }

    jbyteArray payload = toJByteArray(env, event.payload);
    jstring message = utf8ToJString(env, event.message);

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
    env->DeleteLocalRef(clazz);
    return object;
}

jobjectArray emptyEventArray(JNIEnv* env) {
    jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
    if (clazz == nullptr) {
        return nullptr;
    }
    jobjectArray out = env->NewObjectArray(0, clazz, nullptr);
    env->DeleteLocalRef(clazz);
    return out;
}

jobjectArray toNativeEventArray(JNIEnv* env, const std::vector<hfp::NativeEvent>& events) {
    jclass clazz = env->FindClass("com/huixin/outbound/hardware/hfp/HfpNativeEvent");
    if (clazz == nullptr) {
        return nullptr;
    }

    env->EnsureLocalCapacity(16);
    jobjectArray out = env->NewObjectArray(static_cast<jsize>(events.size()), clazz, nullptr);
    env->DeleteLocalRef(clazz);
    if (out == nullptr) {
        return nullptr;
    }

    for (size_t i = 0; i < events.size(); i++) {
        jobject obj = toNativeEventObject(env, events[i]);
        if (obj != nullptr) {
            env->SetObjectArrayElement(out, static_cast<jsize>(i), obj);
            env->DeleteLocalRef(obj);
        }
    }
    return out;
}

}  // namespace hfp_jni
