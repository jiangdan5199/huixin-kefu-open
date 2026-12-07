<div align="center">

# 慧欣客服

**Android 原生 AI 外呼应用 · 纯 Java + C++ 蓝牙 HFP 协议栈**

[![License](https://img.shields.io/badge/License-非商业研究许可-red.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B-blue.svg)]()
[![Language](https://img.shields.io/badge/Language-Java%2011%20%2B%20C%2B%2B20-orange.svg)]()
[![Non-Commercial](https://img.shields.io/badge/用途-仅限学习研究-brightgreen.svg)]()

</div>

---

## ⚠️ 使用边界声明（请务必先读）

> **本项目仅供个人学习、技术研究与参考之用。**

| | |
| --- | --- |
| 🚫 **禁止商业用途** | 不得用于任何以获取经济利益或商业竞争优势为目的的场景，包括销售、租赁、收费授权、作为商业产品或服务的组成部分、商业机构内部生产环境、商业外包交付、广告营销推广等。 |
| 🚫 **禁止违法用途** | 不得用于任何违反法律法规的行为，包括未经授权的自动外呼、骚扰性电话营销、侵犯公民个人信息、诈骗、非法获取或使用个人信息、违反电信管理规定等。 |
| ✅ **仅作研究参考** | 允许在个人学习、技术研究、学术探讨范围内阅读、编译、运行、调试与修改本项目。 |

**本项目为非商业开源项目。** 完整条款见 [LICENSE](LICENSE)，下载或使用本项目即视为同意该协议全部条款。

### 使用前你必须自行确认的事

本项目涉及**自动外呼、电话录音、语音识别与合成**等能力，不同国家和地区对此有严格的法律监管要求。使用前你必须：

1. 自行确认并遵守所在司法辖区的全部适用法律、法规与行业规范；
2. 自行取得所有必要的授权、许可与同意，**包括被叫方的明示同意**；
3. 自行履行录音告知义务与数据合规义务；
4. 自行承担因使用本项目产生的全部法律责任。

**作者不对任何因使用本项目导致的法律后果、处罚、赔偿或损失承担责任。**

---

## 项目简介

慧欣客服是一款免 SIP 线路的轻量 AI 外呼 Android 应用。它通过 **USB 蓝牙适配器 + 目标手机 HFP 音频桥接** 的方式拨打电话，配合**阿里云百炼全双工云端 API** 实现实时语音对话，并在通话结束后自动完成意向分析与纪要生成。

**核心特点：**

- **不接 SIP 中继**：全部通话硬件能力收敛在 USB 蓝牙 HFP 桥接模块
- **纯 Java 技术栈**：不依赖 Kotlin / Compose，Java 11 + XML ViewBinding + Room
- **自研 C++ 蓝牙协议栈**：从 HCI 层开始实现的完整 HFP 协议栈，单一共享库 `libhuixin_hfp.so`
- **8kHz 零重采样直通**：SCO 音频直接对接云端 ASR / TTS，避免二次插值失真
- **阶段分步提词 + 全局意图路由**：AI 按预设阶段推进对话，挂断由模型判断

### 技术规格

| 项目 | 值 |
| --- | --- |
| 包名 | `com.huixin.outbound` |
| 语言 | 纯 Java（Java 11 语法）+ C++20 |
| 适配范围 | `minSdk 24`（Android 7.0）~ `targetSdk 35`（Android 15） |
| 原生层 | 单一共享库 `libhuixin_hfp.so`（arm64-v8a / armeabi-v7a / x86_64） |
| 数据存储 | Room（11 张表 / 6 个 DAO） |
| 网络 | OkHttp3 + Gson |
| 界面 | XML ViewBinding（90 个布局） |

---

## 应用截图

<table>
<tr>
<td align="center" width="25%"><img src="docs/screenshots/01-workbench.png" width="180"><br><b>工作台</b><br>外呼总量、接通率、时段趋势、最近通话</td>
<td align="center" width="25%"><img src="docs/screenshots/02-tasks.png" width="180"><br><b>外呼任务</b><br>批量排班、队列管理、进度与接通率</td>
<td align="center" width="25%"><img src="docs/screenshots/03-dialer.png" width="180"><br><b>电话拨打</b><br>智能体切换、号码输入、拨打备注</td>
<td align="center" width="25%"><img src="docs/screenshots/04-agents.png" width="180"><br><b>智能体</b><br>数字员工配置、试听、话术与知识引擎</td>
</tr>
<tr>
<td align="center" width="25%"><img src="docs/screenshots/05-customers.png" width="180"><br><b>客户管理</b><br>意向分级、档案与录音、批量管理</td>
<td align="center" width="25%"><img src="docs/screenshots/06-knowledge.png" width="180"><br><b>任务知识库</b><br>文档切片、召回测试、命中统计</td>
<td align="center" width="25%"><img src="docs/screenshots/07-call-detail.png" width="180"><br><b>通话详情</b><br>多次呼叫时间轴、录音、意向演变</td>
<td align="center" width="25%"><img src="docs/screenshots/08-intent-analysis.png" width="180"><br><b>意向分析</b><br>4 维评分、关键槽位、通话纪要</td>
</tr>
</table>

> 截图中所有客户姓名、手机号、任务与通话内容均为**演示数据**，号码为虚拟号段。

---

## 功能模块

### 工作台
外呼总量与接通率统计、时段趋势柱状图、预约回拨提醒、待办任务、最近通话列表（智能体头像 / 纪要 / 时长），以及四象限快捷入口与新机 3 步引导。

### 外呼任务
批量外呼排班中心，支持**客户库、表格、粘贴**三种导入方式。任务卡片展示已呼 / 接通 / 高意向数量与进度条，可查看队列、启动与暂停。

### 电话拨打
当前外呼智能体切换、号码输入或选择客户、本次拨打备注、拨号键盘。HFP 已连接时走 AI 模式（AI 对话、录音、转写、意向分析），未连接时降级为系统直拨并明确告知能力差异。

### 智能体
AI 外呼数字员工配置，支持自定义上传头像、试听音色与话术热更新。每个智能体包含开场白、阶段流程、全局意图、耳语预设话术，并可挂载知识库。

### 客户管理
客户资产池，支持意向分级（A / B / C / D 类）筛选、搜索、导入、新增与批量管理，可查看客户档案与录音、自定义变量、跟进记录。

### 任务知识库
支持 PDF / Word / Markdown / FAQ 等多种文档类型，按分类管理并切分为知识切片。通话中由 AI 按秒级引用，并提供召回测试与命中统计。

### 通话详情与意向分析
多次呼叫时间轴、录音播放（支持倍速与声文联动）、意向演变轨迹、4 维意向评分（需求明确度 / 预算匹配度 / 决策时机 / 情绪积极度）、关键槽位提取、通话纪要，以及质检合规与敏感词告警。

### 系统配置
阿里云百炼 API Key 配置（加密存储）、接口测速、蓝牙 HFP 配对、外呼数据导出、质检开关（静默超时处理 / 自动保存录音 / 自动生成纪要 / 手机号脱敏）、演示数据写入与清除。

---

## 目录结构

```
huixin-kefu-open/
├── app/
│   ├── build.gradle                     # 纯 Java 工程配置（脱糖、ViewBinding、CMake）
│   ├── proguard-rules.pro               # Room / DTO / JNI / Gson 白名单
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/
│       │   │   ├── demo/                # 演示数据
│       │   │   ├── firmware/realtek/    # 蓝牙适配器固件与配置
│       │   │   ├── markers/             # 通话信号标记词典
│       │   │   ├── prompts/             # 提示词模板与规则（业务话术不写进代码）
│       │   │   └── sensitive/           # DFA 敏感词库
│       │   ├── cpp/                     # 原生 HFP 协议栈（按子系统分目录）
│       │   │   ├── core/                # 引擎类定义、公共 API、事件分发
│       │   │   ├── hci/                 # HCI 常量、报文构建、初始化序列、事件处理
│       │   │   ├── l2cap/               # L2CAP 信令、SDP 客户端
│       │   │   ├── rfcomm/              # RFCOMM 编解码与信道
│       │   │   ├── hfp/                 # SLC 建立与 AT 指令解析
│       │   │   ├── sco/                 # SCO 档位、音频、传输桥接
│       │   │   ├── usb/                 # USB 等时传输
│       │   │   ├── vendor/realtek/      # Realtek 固件补丁
│       │   │   ├── util/                # 字节 / MAC / LinkKey 工具
│       │   │   └── jni/                 # JNI 桥接
│       │   ├── java/com/huixin/outbound/
│       │   │   ├── data/                # db / prefs / repository
│       │   │   ├── hardware/hfp/        # USB 适配器、HFP 控制、SCO 音频路由、重采样
│       │   │   ├── service/ai/          # 百炼全双工引擎、阶段意图编排、RAG、质检
│       │   │   ├── service/call/        # 前台服务、会话编排、录音、敏感词、通话控制
│       │   │   ├── ui/                  # 各功能模块界面
│       │   │   └── util/                # 线程池、日志、CSV/PDF 解析、权限、时间、JSON
│       │   └── res/                     # 布局、图标、主题、颜色
│       └── test/                        # 单元测试
├── docs/
│   ├── screenshots/                     # 应用截图
│   └── wechat-qrcode.jpg               # 联系二维码
├── scripts/                             # 构建与原生校验脚本
├── gradle/
├── build.gradle
├── settings.gradle
├── gradle.properties
├── gradlew / gradlew.bat
├── LICENSE
└── README.md
```

---

## 快速开始

### 环境要求

- **JDK**：11 或更高
- **Android SDK**：compileSdk 35
- **Android NDK**：27.x（原生层编译）
- **CMake**：3.22.1
- **Android Studio**：Ladybug 或更新版本（推荐）

### 构建

```bash
# 克隆仓库
git clone <repository-url>
cd huixin-kefu-open

# 调试包（含原生三架构编译）
./gradlew assembleDebug

# 正式包（R8 混淆 + 资源压缩）
./gradlew assembleRelease

# 或使用脚本一键构建调试包
./scripts/build_debug.sh
```

仅原生层独立编译（排查 C++ 问题，不经过 Gradle）：

```bash
./scripts/verify_native_symbols.sh arm64-v8a
```

### 硬件准备

AI 模式需要以下硬件：

1. **USB 蓝牙适配器**：Realtek RTL8761BU 芯片，通过 USB OTG 接入本机
2. **目标手机**：插入 SIM 卡，开启蓝牙并允许被搜索
3. **USB OTG 线**：连接适配器与运行本应用的设备

首次使用时，在「系统配置 → 蓝牙 HFP 配对」中完成适配器与目标手机的绑定。

### 配置 AI 能力

本项目**不内置任何 API Key**。使用 AI 对话能力需自行注册阿里云百炼账号：

1. 在「系统配置 → 阿里云百炼配置」中填写 API Key（加密存储于设备本地）
2. WorkspaceId 可留空，会自动使用公共域名
3. 使用「接口测速」验证 ASR / LLM / TTS 三条链路连通性

使用的模型：

| 环节 | 模型 ID |
| --- | --- |
| 语音识别（ASR） | `fun-asr-flash-8k-realtime` |
| 大语言模型（LLM） | `deepseek-v4.1-flash-1017` |
| 语音合成（TTS） | `qwen-audio-3.1-tts-flash` |

> 模型名称与参数可能随阿里云百炼平台更新而变化，请以官方文档为准。

---

## 实现要点

### 蓝牙 HFP 协议栈

原生层从 HCI 层开始完整实现了蓝牙 HFP 协议栈：

- **HCI**：初始化序列、连接管理、配对（SSP）、事件处理
- **L2CAP**：信令信道、SDP 客户端
- **RFCOMM**：帧编解码、FCS 校验、多路复用
- **HFP**：SLC 建立、AT 指令解析与拨号挂断控制
- **SCO**：档位协商、双向 8kHz PCM 音频
- **USB**：等时传输、端点选择与分帧

配对走 SSP（安全简单配对），收到传统 PIN 请求直接拒绝。

### 实时语音链路

```
目标手机（SIM 通话）
   │  蓝牙 HFP（8kHz SCO，16-bit PCM，20ms/帧）
   ▼
USB 蓝牙适配器（Realtek RTL8761BU）
   │  USB 等时传输
   ▼
HFP 协议栈（C++）
   │  AT 指令控制 + 双向 PCM
   ▼
Java 层：硬件桥接与音频路由
   ├──► 语音识别（ASR）上行
   ├──◄ 语音合成（TTS）下行
   └──► 录音（左声道客户 / 右声道 AI）
```

### 对话编排

- **阶段推进**：按智能体配置的阶段流程逐步引导，每阶段有独立提示词、目标槽位与推进条件
- **意图路由**：全局意图分类器识别客户意图，可执行返回原阶段、跳转阶段、预约回拨、拒绝挂断、结束通话等动作
- **挂断由模型控制**：挂断类动作一律须经模型分类确认，代码中不存在硬编码的自动挂断
- **软打断**：语音活动检测命中后不立即切断，而是开启决策窗口等待识别文本裁决，仅当出现实质内容时才打断
- **静默阶梯**：客户长时间静默时按阶梯处理，从确认线路、收窄成是否题，到由模型决定礼貌收尾
- **知识库召回**：通话中按智能体挂载的知识库范围检索，未挂载时不会引用任何政策与报价

### 通话后处理

挂断后自动完成 4 维意向评分、关键槽位提取、通话纪要生成、意向等级判定与质检合规检查（含 DFA 敏感词预警）。

---

## 演示数据

「系统配置 → 演示与自检 → 演示数据」提供**写入 / 清除**两个入口，用于界面与链路自检。

- 数据源：`app/src/main/assets/demo/demo_data.json`
- 全部条目带「演示」标识，号码为虚拟固话号段
- 演示任务只会写入「已暂停 / 已完成」，**绝不自动触发真实拨打**
- 清除时按主键精确回滚，与真实数据冲突的条目整条跳过，不会覆盖用户数据

---

## 第三方组件

本项目使用了以下第三方开源组件与素材，各自适用其原有许可协议：

| 组件 | 用途 |
| --- | --- |
| AndroidX（core / appcompat / fragment / recyclerview / room / security-crypto 等） | 基础框架与数据存储 |
| Material Components | 界面组件 |
| OkHttp3 | 网络请求 |
| Gson | JSON 序列化 |
| Glide | 图片加载 |
| MPAndroidChart | 图表 |
| usb-serial-for-android | USB 串口兜底通道 |
| Realtek RTL8761BU 固件 | 蓝牙适配器固件 |

本项目的许可协议不改变、不覆盖、不取代任何第三方组件原有的许可条款。

---

## 已知限制

1. **真机验证范围有限**：语音链路的端到端表现、8kHz 直通音质、USB 热拔插恢复等能力需在目标机型上自行验证。
2. **依赖云端服务**：AI 对话能力依赖阿里云百炼服务，需自行注册并承担相应费用。
3. **硬件依赖**：AI 模式需要特定型号的 USB 蓝牙适配器与目标手机。
4. **Android 7.0 兼容性**：低版本设备上的脱糖库、控件范围与密钥存储降级路径需自行验证。
5. **模型可用性**：第三方模型名称与参数可能随平台更新变化，需按官方文档调整配置。

---

## 联系作者

<div align="center">

<img src="docs/wechat-qrcode.jpg" width="240" alt="微信二维码">

**扫码添加微信，交流学习与技术研究**

</div>

> 添加时请备注「慧欣客服」，非商业技术交流优先。

---

## 许可协议

本项目采用 **[慧欣客服非商业研究许可协议](LICENSE)**。

**核心条款摘要：**

- ✅ 允许个人学习、技术研究、学术探讨范围内的阅读、编译、运行、调试与修改
- ✅ 允许在非商业前提下原样分享，但须完整保留协议与声明
- 🚫 **禁止任何商业用途**
- 🚫 **禁止任何违法用途**
- 🚫 禁止移除版权声明与许可协议
- 🚫 禁止申请专利或主张为原创作品
- ⚠️ 按「现状」提供，不附带任何担保；作者不承担任何法律责任

**Copyright © 2026 慧欣智能体 · 保留所有权利**

---

<div align="center">

**本项目为非商业开源项目，仅供学习与研究参考。**

**严禁用于任何商业用途或违法用途。**

</div>
