#pragma once

#include <jni.h>

#include <cstdint>
#include <vector>

#include "hfp_stack_engine.h"

// JNI <-> native 的事件/数组转换辅助函数，定义在 hfp_jni_events.cpp。
namespace hfp_jni {

std::vector<uint8_t> toByteVector(JNIEnv* env, jbyteArray input);
std::vector<int16_t> toShortVector(JNIEnv* env, jshortArray input);
jbyteArray toJByteArray(JNIEnv* env, const std::vector<uint8_t>& input);
jshortArray toJShortArray(JNIEnv* env, const std::vector<int16_t>& input);
jobject toNativeEventObject(JNIEnv* env, const hfp::NativeEvent& event);
jobjectArray toNativeEventArray(JNIEnv* env, const std::vector<hfp::NativeEvent>& events);
jobjectArray emptyEventArray(JNIEnv* env);

}  // namespace hfp_jni
