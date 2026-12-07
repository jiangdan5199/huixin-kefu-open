# scripts

工程脚本目录，与业务代码分离。

| 脚本 | 用途 |
| --- | --- |
| `build_debug.sh` | 一键构建调试包（含原生三架构编译）并输出 APK 路径 |
| `verify_native_symbols.sh` | 不经过 Gradle 独立编译 C++ 核心，校验 JNI 导出符号、未定义符号与编译告警 |

用法：

```bash
# 构建调试包
./scripts/build_debug.sh

# 校验原生层（可指定 ABI：arm64-v8a / armeabi-v7a / x86_64）
./scripts/verify_native_symbols.sh arm64-v8a
```
