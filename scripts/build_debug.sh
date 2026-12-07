#!/usr/bin/env bash
# 一键构建调试包（含原生三架构编译），并打印 APK 产物路径。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

./gradlew assembleDebug --no-daemon

APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
if [ -f "$APK" ]; then
  echo "构建完成: $APK"
  du -h "$APK"
else
  echo "未找到 APK 产物" >&2
  exit 1
fi
