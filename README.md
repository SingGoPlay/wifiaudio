# 🎧 WiFiAudio — 无线音频广播（KernelSU / Magisk 模块）

把手机变成 **WiFi 音频发射器**：实时捕获设备播放的所有音频（媒体 / 游戏 / 通知 / 系统音效 / VoIP 通话），通过局域网 WiFi 广播出去，另一台设备（Android 手机/平板 或 PC）即可实时收听。

**✅ 纯 KernelSU 模块**（v4.21 起；支持热安装：刷完即生效，无需重启）

> **📌 关于 v4.21 源码状态**：v4.20 曾由构建产物逆向恢复（见 [CHANGES_4.18_to_4.20.md](CHANGES_4.18_to_4.20.md)）；v4.21 起 `apps-android` 回退到 **v4.18 的 Kotlin 源码**（反编译的 Java/Compose 无法编译），发送端保留 v4.20 的 **PCM-only** 逻辑并修复了反编译错误。
> 4.20 起**编码链路下线，仅传输未压缩 PCM**；模块自 v4.21 起为纯 KernelSU 模块（customize.sh + 热安装）。

## ✨ 功能特性

| 特性 | 说明 |
|---|---|
| 🎵 全量音频捕获 | 媒体、游戏、通知、闹钟、系统音效、**VoIP 通话**（微信语音等）全覆盖 |
| 🗜️ **三种编码全可用** | **PCM** 无损直通 / **OPUS** 软解（libopus）/ **AAC** 软解（fdk-aac）——软解绕开 MediaCodec 兼容性问题 |
| 🎮🎵 模式预设 | 游戏=低延迟（UDP+小缓冲），音乐=高音质稳定（TCP+大缓冲） |
| ⚡ UDP / TCP 可选 | UDP 更低延迟；TCP 可靠稳定（发送端决定，接收端自动跟随） |
| 🔬 **高采样率 PCM** | 支持 48k / 96k / 192kHz（自动跟随设备输出能力，Hi-Res 直通） |
| 📡 多端同时接收 | 局域网广播，多个接收端可同时连接 |
| 📱 管理器配置 | 发射端所有配置用 **WiFiAudio 管理器 App** 完成（root 直连，KernelSU/Magisk 通用） |
| 🎛️ 预设系统 | 4 个系统预设 + 自定义预设（支持中文名） |
| 📊 实时统计 | 协议/编码/采样/码率/缓冲/**实时延迟**/跳帧/下溢（接收端每秒刷新） |
| 🔊 测试音 | 1kHz 正弦波验证扬声器链路 |
| 🌙 夜间模式 | 深色/浅色一键切换 |
| 🎙 虚拟麦克风 | 接收端可把本机麦克风经 WiFi 回传给发射端，发射端 App 的录音输入改用接收端麦克风（管理器 App 已内置 LSPosed 模块，在 LSPosed 里启用「WiFiAudio 管理器」并勾选目标 App） |
| ⏺ PCM 录制 | 接收端可把收到的 PCM 音频录成 WAV，保存到 Music/WiFiAudio，分段时长可选 1/5/15/30/60 分钟或自定义 1–360 分钟 |
| 🎛 控制中心磁贴 | 管理器 App 提供快捷设置磁贴（WiFiAudio 发射），控制中心一键开启/关闭发射端 |
| 🔋 默认省电 | 默认关闭，零进程零功耗 |

## 📦 交付物（release/）

```
release/
├── wifiaudio-ksu.zip          ← KernelSU/Magisk 模块（发送端）
├── WifiAudioReceiver.apk      ← 接收端 App（另一台 Android 设备）
└── WifiAudioManager.apk       ← 发射端管理 App（root 直连）
```

## 🚀 快速上手

1. 发送端手机刷 `wifiaudio-ksu.zip` → 重启
2. 管理 App 开启「启用广播」
3. 接收端装 `WifiAudioReceiver.apk` → 自动发现或填 IP → 连接 → 出声
4. PC 播放：VLC 打开 `http://<发送端IP>:47801/stream`

## 🔬 工作原理

```
┌─────────────── 发送端 (KSU/Magisk 模块, root) ───────────────┐
│ app_process 以 root 启动 (SELinux 域自动适配)                 │
│  AudioPolicy loopback (Android 13+ 官方API, root 反射)        │
│   ├─ 匹配所有 usage + VoIP 通话捕获                           │
│   └─ ROUTE_FLAG_LOOP_BACK[_RENDER] → 48k/96k/192k PCM         │
│  Mixer（捕获线程同步分发 → 各 Sink）                          │
│        ├─► TCP 流服务器 (47800, 裸 PCM)                       │
│        ├─► UDP 流服务器 (48800, seq + PCM)                    │
│        ├─► HTTP 流 (47801, WAV 头, VLC/浏览器)                │
│        └─► 编码器: MediaCodec OPUS/AAC → 软解接收端            │
└───────────────────────────────────────────────────────────────┘
        │ WiFi 局域网
        ▼
┌─────────────── 接收端 ───────────────────────────┐
│ Kotlin + Compose + miuix (MIUI 风格)             │
│  TCP: PcmJitterBuffer 自适应缓冲（欠载驱动）      │
│  UDP: seq 排序 + 毫秒级抖动队列                    │
│  PCM: AudioTrack 直通 / AAudio exclusive          │
│  OPUS/AAC: 硬解优先 → libopus/fdk-aac 软解兜底    │
└──────────────────────────────────────────────────┘
```

## 🗂️ 目录结构

```
├── wifiaudio/           发送端模块 + 旧版命令行构建（Java）
│   ├── module/          KernelSU/Magisk 模块本体
│   ├── server/          捕获服务 Java 源码（app_process）
│   └── receiver/        旧版接收端（纯 Java View）
├── apps-android/        新版 App（Kotlin + Compose + miuix，Gradle 构建）
│   ├── receiver/        接收端
│   └── manager/         发射端管理器
├── release/             发行版安装包
```

## 🛠️ 从源码构建

**命令行链路**（发送端模块 + 旧版）：
```bash
bash build_all.sh    # → wifiaudio/build/wifiaudio-ksu.zip 等
```

**Gradle 链路**（新版 Kotlin App，在 apps-android/ 下）：
```bash
cd apps-android
gradle :receiver:assembleRelease :manager:assembleRelease
```
> 构建依赖：Android SDK（compileSdk 36+）、JDK 17、Gradle 8.13、AGP 8.13.2、Kotlin 2.3.20、Compose Multiplatform 1.10.3、[miuix 0.9.x](https://github.com/compose-miuix-ui/miuix)
> JNI 软解库（libopus / fdk-aac / AAudio）已编译好放于各模块 `jniLibs/`，可用 NDK clang 重新编译

## 📜 致谢

- 音频捕获方案参考 [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy)（Apache-2.0）
- UI 基于 [compose-miuix-ui/miuix](https://github.com/compose-miuix-ui/miuix)（MIUI 风格 Compose 库）
- OPUS 基于 [Xiph.Org libopus](https://opus-codec.org/)（BSD-3-Clause）
- AAC 基于 Fraunhofer FDK AAC

## 📋 版本历史

| 版本 | 里程碑 |
|---|---|
| v4.28 | 虚拟麦克风并入管理器 App（删除独立 WifiAudioMicHook.apk）；删除旧 Java 接收端/旧管理器/audiotest/接收端遗留解码链路（约 6,600 行，代码量 -41%，接收端 APK 13.4→11.0MB）；修复录制封口阻塞主线程 1.5s；录制缓冲池化；管理器状态+日志合并为一次 su 调用；新增 9 个属性测试（WAV/协议/版本/麦克风流）与 aaudio 依赖检查脚本；版本号 4.28（428） |
| v4.27 | 新增「虚拟麦克风」：接收端麦克风经 WiFi 回传，发射端通过 LSPosed 模块 `WifiAudioMicHook.apk` hook `AudioRecord`，让发射端 App 把接收端麦克风当自己的麦克风（发射端硬件麦克风不再使用，接收端离线自动回退）；模块 v3.12（312）；版本号 4.27（427） |
| v4.26 | 接收端新增 PCM 录制为 WAV，保存到 Music/WiFiAudio，可按 1/5/15/30/60 分钟或自定义分钟数自动分段；版本号 4.26（426） |
| v4.25 | 接收端 / 管理器新增 **Material 3 Expressive** 界面，与 Miuix 二选一（外观 → 界面风格）；接收端「实时状态」置顶并按连接结果着色（播放绿 / 失败红 / 未连接灰）；版本号 4.25（425） |
| v4.24 | 接收端 / 管理器界面改用 **Miuix 0.9.5-rc06** 组件库重写（设置项、卡片、下拉、开关、弹窗、提示条），界面文案精简；构建链升级 AGP 9.5.3 / Gradle 9.9.3 / Kotlin 2.5.0 / compileSdk 37.2 / JDK 21；版本号 4.24（424） |
| v4.23 | 管理器新增控制中心快捷磁贴「WiFiAudio 发射」（自定义图标，一键开启/关闭发射端）；接收端/管理器升级到 4.23 (423) |
| v4.22 | 三档 mode：**⚖ 均衡 / ⚡ 极致低延迟**（UDP + 2.5ms 小包 + 接收端 20ms 缓冲 + 丢包补静音）/**🎵 极致高音质**（TCP + 大队列合批写 + 160ms 缓冲）；AAudio 缓冲容量钳到 20–80ms（不再涨到 180ms）、欠载判定与自适应水位按「队列+输出缓冲」总水位算；UI 换 **Material 3 + Monet 动态取色**、三态主题（跟随系统/浅色/深色）；发射端 UI 清理（去 miuix 依赖、去 OPUS/AAC 残留、WebUI/presets 三档化）；模块 v3.11 |
| v4.21 | 发送端从反编译恢复中修复（23 个编译错误 + `registerAudioPolicyStatic` 判断写反导致无法捕获）；`apps-android` 回退到 v4.18 Kotlin 并新增「模式」下拉；发送端新增 **音乐模式 `music_stable`**（大缓冲 64 帧 / TCP 队列 256 帧 / 合批写，不管延迟只求不丢帧）；模块改为**纯 KernelSU 形态**（`customize.sh` + `hotinstall.sh`，支持免重启热安装）；模块 v3.10 |
| v4.20 | **编码链路下线，仅保留 PCM**（发送端删 OPUS/AAC 编码器、接收端删 5 个解码类、配置移除 codec/码率）；接收端新增诊断面板、延迟分解、连接预设、AAudio 容错回退、内置测试音；管理器新增服务日志、重启服务、发送队列/分发丢帧统计；发送端新增 `auto_off_min` 定时关闭；模块改为标准刷机包结构（v3.9）。源码由构建产物逆向恢复 |
| v4.18 | 修复 HTTP 流缺响应头（PC/VLC 打不开 `/stream`）；Mixer 线程解耦（编码/UDP 不再阻塞捕获）；编码不匹配返回 409 |
| v4.x | Kotlin + Compose + miuix 重构；自适应缓冲（欠载驱动）；AAudio exclusive；高采样率 PCM；URL/端口转发支持 |
| v3.x | AAC 双模式、fdk-aac 软解、libopus 软解、配置迁移 |
| v2.x | OPUS 软解成功、配置迁移 |
| v1.0 | 首个可用版本（PCM + MediaCodec 编码） |
