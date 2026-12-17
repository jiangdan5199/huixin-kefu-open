#!/usr/bin/env bash
# 原生层符号一致性校验：独立编译 C++ 核心并检查 JNI 导出符号与未定义符号。
# 用途：验证 C++ 拆分/重构后 ABI 未被破坏（不经过 Gradle）。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CPP_DIR="$ROOT/app/src/main/cpp"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$SDK" ]; then
  if [ -d "$HOME/Library/Android/sdk" ]; then
    SDK="$HOME/Library/Android/sdk"
  else
    SDK="$HOME/Android/Sdk"
  fi
fi
CMAKE="$SDK/cmake/3.22.1/bin/cmake"
NINJA="$SDK/cmake/3.22.1/bin/ninja"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/27.0.12077973}"
TOOLCHAIN="$NDK/build/cmake/android.toolchain.cmake"
case "$(uname -s)" in
  Darwin) HOST_TAG="darwin-x86_64" ;;
  Linux) HOST_TAG="linux-x86_64" ;;
  *) HOST_TAG="linux-x86_64" ;;
esac
NM="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-nm"
OBJDUMP="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-objdump"

ABI="${1:-arm64-v8a}"
BUILD_DIR="/tmp/huixin-native-verify-$ABI"

for tool in "$CMAKE" "$NINJA" "$NM" "$OBJDUMP"; do
  if [ ! -x "$tool" ]; then
    echo "缺少工具: $tool" >&2
    exit 1
  fi
done

rm -rf "$BUILD_DIR"
"$CMAKE" -S "$CPP_DIR" -B "$BUILD_DIR" -G Ninja \
  -DCMAKE_MAKE_PROGRAM="$NINJA" \
  -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
  -DANDROID_ABI="$ABI" \
  -DANDROID_PLATFORM=android-24 \
  -DCMAKE_BUILD_TYPE=Release > "$BUILD_DIR.configure.log" 2>&1

"$CMAKE" --build "$BUILD_DIR" > "$BUILD_DIR.build.log" 2>&1 || {
  echo "原生编译失败，日志见 $BUILD_DIR.build.log" >&2
  tail -40 "$BUILD_DIR.build.log" >&2
  exit 1
}

SO="$BUILD_DIR/libhuixin_hfp.so"
WARNINGS=$(grep -c "warning:" "$BUILD_DIR.build.log" || true)
JNI_COUNT=$("$NM" -D --defined-only "$SO" | awk '{print $3}' | grep -c '^Java_' || true)
UNDEFINED=$("$NM" -D --undefined-only "$SO" | awk '{print $2}' | sort | wc -l | tr -d ' ')

echo "ABI            : $ABI"
echo "库大小         : $(du -h "$SO" | cut -f1)"
echo "编译告警       : $WARNINGS"
echo "JNI 导出符号数 : $JNI_COUNT"
echo "未定义符号数   : $UNDEFINED"

if [ "$WARNINGS" -gt 0 ]; then
  echo "存在编译告警，请检查 $BUILD_DIR.build.log" >&2
  exit 1
fi

if "$OBJDUMP" -p "$SO" | grep -q "LOAD"; then
  if "$OBJDUMP" -p "$SO" | grep "LOAD" | grep -vq "2\*\*14"; then
    echo "警告: 存在非 16KB 对齐 LOAD 段（检查 max-page-size）" >&2
    "$OBJDUMP" -p "$SO" | grep "LOAD" >&2
    exit 1
  fi
fi

echo "原生层校验通过（16KB 页对齐已验证）"
