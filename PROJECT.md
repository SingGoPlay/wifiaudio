# WiFiAudio 项目说明书（新 AI / 新对话 · 无上下文版）

> 最后更新：2026-12-24 ｜ 当前版本 **v4.28**（已提交 / 已发布：GitHub master + Release v4.28）
> 读完本文件 + 目标模块源码即可继续干活。**别乱重构、别改协议、构建前先确认环境。**

---

## 0. 30 秒速览

**WiFiAudio** 把 Android 手机变成「系统级音频发射器」：

| 组件 | 包名 | 说明 |
|---|---|---|
| **发射端模块** `wifiaudio-ksu.zip` | —（KernelSU 模块，v3.11） | root 下用 `app_process` 跑 Java 服务，**AudioPolicy loopback 反射捕获全部系统音频**（媒体/游戏/通知/铃声/**VoIP 通话**），经 WiFi 广播（TCP / UDP / HTTP） |
| **接收端 App** | `com.wifiaudio.receiver` | 另一台设备实时播放（PCM 直通 → AudioTrack / AAudio） |
| **管理器 App** | `com.wifiaudio.manager` | 配置发射端（root 直连）、启停服务、状态/日志 |

- 4.20 起**只传 PCM16**（OPUS/AAC 编码链路已下线，代码里还残留 4.18 的解码文件但没人用）。
- 4.21 起模块改为**纯 KernelSU 模块**（删了 Magisk 的 META-INF/install.sh），**支持热安装**（刷完免重启）。
- 4.22 起 **三档 mode**：`balanced`（均衡）/ `turbo`（极致低延迟）/ `hifi`（极致高音质）、AAudio 修复。
- 4.24 起两个 App 的界面改用 **Miuix 0.9.5-rc06**（top.yukonga.miuix.kmp）组件库重写，构建链升级为 AGP 9.5.3 / Gradle 9.9.3 / Kotlin 2.5.0 / Compose 1.13 / compileSdk 37.2 / JDK 21。
- 4.25 起两个 App 同时提供 **Miuix** 与 **Material 3 Expressive（material3 1.5.0）** 两套界面，在外观设置里切换（SharedPreferences `ui_style` = `miuix` / `m3e`，默认 miuix）。
- **版本号**：App 端必须统一 —— **4.28 / 428**（接收端 / 管理器两个 APK，虚拟麦克风已并入管理器）；模块 `module.prop` 独立版本线 —— **v3.12 / 312**。

---

## 1. 一张图看懂数据流

```
【发送端 · root 进程 com.wifiaudio.Main (app_process)】
  AudioLoopbackCapture（反射 AudioPolicy / AudioMix / AudioMixingRule）
    → Mixer（捕获线程只入队；独立 mixer-dispatch 线程串行分发，队列满丢最旧 + mixerDrops 计数）
       ├─ StreamServer  TCP 47800  每客户端队列 + 发送线程（hifi 模式合批写 / Nagle / SNDBUF 512K）
       ├─ UdpServer     UDP 48800  (tcp+1000)  4字节大端 seq + payload；turbo 模式 480B 小包
       ├─ HttpServer    HTTP 47801 /stream(WAV PCM) /stream.aac /stream.opus /status /
       └─ DiscoveryServer  UDP 广播 47802（局域网发现）
  CallCapture（可选，蜂窝通话）

【接收端 App】
  TCP: socket 读 → PcmJitterBuffer（预缓冲 target + 欠载驱动自适应 + 漂移伺服 dropSamples）
  UDP: TreeMap<seq,payload> 抖动队列 → seq 缺口补静音
  → PCM: AudioTrack（默认） / AAudio（JNI，exclusive 低延迟）
  → 统计：延迟/缓冲/跳帧/下溢 通过 StateListener 内存回调（不要用广播）
```

### 协议要点（**改动前必读，别改**）

**16 字节格式头**（TCP 连接后 / UDP 每个格式包；`WFAU` magic）：

| 偏移 | 含义 |
|---|---|
| 0..3 | `WFAU` |
| 4 | version = 1 |
| 5 | codec：0=PCM（现在恒 0）、1=AAC、2=OPUS（旧） |
| 6..9 | sampleRate（小端 uint32） |
| 10 | channels |
| 11 | bitsPerSample（PCM 时 16） |
| 12 | **mode**：0=balanced、1=turbo、2=hifi（旧语义：0=music 1=game 2=music_stable，接收端对 2 的默认按 music 处理） |
| 13 | transport：0=tcp、1=udp（**发送端实际使用的传输**，接收端固定 auto 跟随） |
| 14..15 | senderLatencyMs（小端，4.20 起；发送端估算延迟） |

- **TCP**：头之后是**连续裸 PCM 字节流**，没有帧边界（不需要长度前缀）。
- **UDP**：数据包 = **4 字节大端 seq** + payload；payload ≤1200B（turbo 模式 480B = 120 帧 = 2.5ms）。客户端先发 4 字节 `WFAU` 加入；服务端回 16B 格式头（每 1s 重发），6 秒无心跳移除。
- **HTTP**：`/stream` → `Content-Type: audio/wav` + WAV 头 + PCM 流（**必须先写响应头再写流**，无 Content-Length，`Connection: close`）；`/status` → JSON；`/` → 说明页。
- **发现**：UDP 47802 广播（`DiscoveryServer`）。

---

## 2. 三档 mode（v4.22 核心）

`config.json` 的 `mode`（同时按上表写进协议头 `mode` 字节），代码在 `Config.modeCode()`：

| 档 | mode 值 | byte | 传输 | 包 | 发送端 | 接收端缓冲 |
|---|---|---|---|---|---|---|
| ⚖ 均衡 | `balanced`（旧 `music`） | 0 | 按 `transport` 配置 | 512 帧 ≈10.7ms | 默认 | `computeBufferMs`→80 / `udpBufferMs`→80 |
| ⚡ 极致低延迟 | `turbo`（旧 `game`） | 1 | **强制 UDP** | **120 帧 = 2.5ms（480B）** | 采集 `AudioRecord.read` 只要 120 帧（`TURBO_READ_FRAMES`）；`UdpServer.payloadBytes=480`（400 包/秒） | TCP 40ms / UDP **20ms**；**UDP seq 缺口补等长静音**（上限 1s） |
| 🎵 极致高音质 | `hifi`（旧 `music_stable`/`stable`） | 2 | **强制 TCP** | 512 帧 | Mixer 队列 64 帧、StreamServer 每客户端队列 256 帧、**合批写（drainTo ≤32 帧）**、Nagle + SO_SNDBUF 512K；UdpServer 队列 128 | **160ms**（自适应 80–160） |

- 兼容旧值：`game→1`、`music_stable/stable→2`、`music→0`（`Config.modeCode()`）。
- 相关常量：
  - `Mixer`：`QUEUE_FRAMES=8`（默认）/ `STABLE_QUEUE_FRAMES=64` / `STABLE_POOL_SIZE=72`（`new Mixer(queueFrames, poolSize)`）
  - `StreamServer`：`MAX_QUEUE_FRAMES=12` / `STABLE_QUEUE_FRAMES=256` / `BATCH_MAX_FRAMES=32` / `STABLE_SEND_BUF_BYTES=512*1024`；`stable = (mode==2)`
  - `AudioLoopbackCapture`：`TURBO_READ_FRAMES=120`、`TURBO_READ_BYTES=480`；`read(buf)` 和 `read(buf, len)`
  - `UdpServer`：`MAX_PAYLOAD_BYTES=1200`、`TURBO_PACKET_FRAMES=120`、`SEND_QUEUE_MAX=4`、`STABLE_SEND_QUEUE_MAX=128`、`SEQ_HEADER_BYTES=4`（**别再把它和队列深度混用**）

---

## 3. 工作区 / 环境（沙箱特有，改动前必读）

> 沙箱是 **ARM64 Ubuntu 24.04 (proot)**，好多官方工具是 **x86_64** 的 → 需要用 **qemu-x86_64** 跑。

### 3.1 /workspace 布局

| 路径 | 内容 |
|---|---|
| `/workspace/wifiaudio-github/` | **git 仓库**（对应 https://github.com/SingGoPlay/wifiaudio，`master`，浅克隆 depth=1 起步） |
| `/workspace/release/` | 最新构建产物：`WifiAudioReceiver.apk`、`WifiAudioManager.apk`、`wifiaudio-ksu.zip`、`使用说明.txt` |
| `/workspace/android-sdk/` | cmdline-tools、`platforms/android-35`、`android-36`、**`android-37.0`**、`build-tools/35.0.0`、**`ndk/27.2.12479018`** |
| `/workspace/toolchain/gradle-8.13/` | Gradle 8.13（`bin/gradle`） |
| `/workspace/toolchain/aapt2` + `aapt2.c` | **aapt2 包装器**（ARM64 可执行，内部 `exec qemu-x86_64 -L x86root …/build-tools/35.0.0/aapt2`） |
| `/workspace/toolchain/x86root/` | x86-64 glibc rootfs（qemu 跑 aapt2 / NDK clang 用；含 libc6、libstdc++6、libgcc_s、**zlib**） |
| `/workspace/ref-v420-apps-android-decompiled/` | v4.20 反编译源码（**历史参考，不要拿来编**） |
| `/workspace/*.zip` | 安装包缓存（cmdtools.zip / gradle-8.13-bin.zip / ndk.zip，可删） |

### 3.2 环境要点（⚠️ 别“优化”）

- **qemu**：`qemu-x86_64-static`（apt `qemu-user-static`）需要 `-L /workspace/tc/x86root`（amd64 libc6/libstdc++6/libgcc-s1/zlib1g 解包在该目录）。
- **aapt2**：`apps-android/gradle.properties` 已设 `android.aapt2FromMavenOverride=/workspace/tc/aapt2`（包装脚本 → qemu 跑 build-tools 37.0.0 的 aapt2）。**不要删**。
- **compileSdk 37.2**（DSL `compileSdk { version = release(37) { minorApiLevel = 2 } }`，需要 AGP 9.x）；平台在 `/workspace/tc/sdk/platforms/android-37.2`，build-tools 在 `/workspace/tc/sdk/build-tools/37.0.0`。
- **Gradle 依赖版本（4.25 起）**：Gradle 9.9.3 / AGP 9.5.3（内置 Kotlin，不再用 `org.jetbrains.kotlin.android`）/ Kotlin compose 插件 2.5.0 / Compose 1.13 / **miuix 0.9.5-rc06**（`miuix-ui-android`、`miuix-preference-android`、`miuix-icons-symbol-android`）/ **material3 1.5.0**（M3E 界面）/ activity-compose 1.13.1
- **JDK 21**（`/usr/lib/jvm/java-21-openjdk-arm64`，需要 jdk-headless 而非 jre，否则报 `does not provide JAVA_COMPILER`）
- **沙箱会杀掉后台进程**：`workspace_shell` 调用一结束，子进程全被 kill →
  **构建必须在同一次 shell 调用里同步跑完**（timeout ≤ 600）。Gradle 增量 ~40-60s，全量 ~3 分钟（能塞进去）。
- **网络**：`apps-android/settings.gradle.kts` 里 aliyun 镜像优先（`maven.aliyun.com`）→ 别把它改成 central 优先（之前 mavenCentral TLS 常被掐）。
  下载大文件用 `curl -C -` 续传；长时间下载分多次调用。
- **apt 安装过的包**：`git curl python3 unzip zip ca-certificates openjdk-17-jdk-headless qemu-user gcc binutils`；
  amd64 .deb 解到 `/workspace/toolchain/x86root`（需要 `/etc/apt/sources.list.d/amd64.sources` 指向 archive.ubuntu.com）。
- x86_64 程序在 qemu 里**无法嵌套 exec x86_64 程序** → NDK clang 要加 **`-fintegrated-cc1`**，链接单独用 `ld.lld`。

### 3.3 真机调试（MCP，手机号 `zcr521` / OnePlus PJZ110）

- 设备上的路径：`/storage/emulated/0/WiFiAudio/{config.json,status.json,capture.log,service.log}`；
  模块：`/data/adb/modules/wifiaudio/`
- 可用 `mcp__OnePlus__zcr521_*` 工具（fs_read / shell / …）。**注意：本环境里 MCP 工具的文本结果有时只看得到「OK: …成功」看不到内容**。
  绕过：`mcp__OnePlus__zcr521_transfer_export`（action=file, path=…）→ 返回一个 `http://<手机IP>:5322/transfer/download/<id>` 的 URL → 在 workspace 里 `curl` 下来；
  或者用 `zcr521_shell` 先把要看的输出写进 `/storage/emulated/0/WiFiAudio/_ls.txt` 再 export。

---

## 4. 仓库目录

```
wifiaudio-github/
├── PROJECT.md                     ← 本文件
├── README.md                      ← 面向用户的功能介绍 + 版本历史
├── CHANGES_4.18_to_4.20.md        ← 历史：4.20 逆向恢复时的变更清单（仅供参考）
├── apps-android/                  ← 两个 Kotlin App（Gradle）
│   ├── build.gradle.kts / settings.gradle.kts / gradle.properties
│   ├── receiver/                  ← 接收端（Kotlin+Compose+M3）
│   │   ├── build.gradle.kts        (versionCode 428 / "4.28")
│   │   └── src/main/
│   │       ├── kotlin/.../MainActivity.kt     (~850 行，全部 UI + 状态)
│   │       ├── java/.../PlayerService.java    (播放服务：TCP/UDP 播放、PcmJitterBuffer、统计)
│   │       ├── java/.../AudioOut.java         (AudioTrack / AAudio 两种输出)
│   │       ├── java/.../AaudioNative.java     (AAudio JNI 声明)
│   │       ├── java/.../{DecoderEngine,AsyncHardDecoder,SoftDecoderEngine,AacDecoder,OpusDecoder}.java  (4.18 遗留，PCM-only 下未用)
│   │       └── jniLibs/{arm64-v8a,armeabi-v7a}/libwifiaudio_aaudio.so（+aac/opus 解码 .so）
│   └── manager/                   ← 管理器（Kotlin+Compose+M3）
│       ├── build.gradle.kts        (versionCode 428 / "4.28")
│       └── src/main/kotlin/.../MainActivity.kt + java/.../RootShell.java
├── wifiaudio/
│   ├── server/                    ← 发送端服务（Java，app_process 跑）
│   │   ├── build.sh               ← javac → jar → d8 → module/bin/wifiaudio.jar
│   │   ├── src/com/wifiaudio/     ← Main, AudioLoopbackCapture, Mixer, StreamServer, UdpServer,
│   │   │                              HttpServer, DiscoveryServer, CallCapture, Config, Status, Util, FakeContext
│   │   └── jni/                   ← aaudio_jni.c + libwifiaudio_aaudio.so(+_v7.so)
│   ├── module/                    ← KernelSU 模块本体（zip 的根）
│   │   ├── customize.sh           ← 安装 + **热安装请求**（MODULE_HOT_INSTALL_REQUEST / MODULE_HOT_RUN_SCRIPT）
│   │   ├── hotinstall.sh          ← 热安装后：服务在跑就 stop→start
│   │   ├── service.sh             ← 开机手动模式（什么都不做）
│   │   ├── uninstall.sh
│   │   ├── bin/wifiaudio.sh       ← start/stop/restart/status/get/set/set-all/read-config
│   │   ├── bin/wifiaudio.jar      ← build.sh 产物
│   │   ├── config.conf / module.prop (v3.11/311) / sepolicy.rule / icon.png
│   │   ├── presets/{balanced,turbo,hifi,movie}.conf
│   │   └── webroot/index.html     ← KernelSU WebUI（三档模式、预设、状态）
│   ├── build_module.sh            ← 打 zip → wifiaudio-ksu-v3.9.zip（文件名是历史遗留，版本看 module.prop）
├── original_artifacts/            ← 4.20 原始 zip/APK（逆向来源，别改）
├── release/                       ← 仓库内 release（zip + 使用说明；*.apk 被 .gitignore）
├── upload_release.sh              ← 一键发 Release（校验 versionName / 删同名资产再传 / sha256 比对）
├── icon*.png / ksu_module_doc.*   ← 杂项/素材（aac.aac、opus.opus 已随旧解码链路删除）
```

---

## 5. 关键技术实现（改之前必读）

### 5.1 发送端 `wifiaudio/server`

- **捕获** `AudioLoopbackCapture`：反射 `android.media.audiopolicy.AudioPolicy/AudioMix/AudioMixingRule`（scrcpy 同款）；
  `CAPTURED_USAGES` 全 usage + `voiceCommunicationCaptureAllowed(true)`；`setRouteFlags(ROUTE_FLAG_LOOP_BACK[_RENDER])`；
  `registerAudioPolicyStatic(policy)` **返回 0 才是成功**（⚠️ 反编译曾把判断写反 → 4.21 修过）。
  采样率 `pcm_rate`：auto/48000/96000/192000（auto 检测设备能力），编码模式曾强制 48k。
  `MAX_READ_FRAMES=512`（48k 时 ~10.7ms/块）；turbo 用 `read(buf, 480)`。
- **Mixer**：捕获线程只拷贝入队（`mixLoopback`）→ 独立 `mixer-dispatch` 线程串行调用所有 `Sink.onPcm`；
  队列 8 帧（hifi 64）+ 缓冲池（24/72 个 2048B）；满则丢最旧 + `Status.mixerDrops`；
  ⚠️ **Sink 必须在 `onPcm` 内拷贝数据，不能保留 pcm 引用**（缓冲会回收复用）。
  *为什么必须解耦*：Opus/Aac 的 `dequeueInputBuffer(20000)`、`UdpServer.send()` 会阻塞，跑捕获线程上会让 AudioRecord 溢出。
- **StreamServer**（TCP 47800）：accept 后写 16B 头（`useUdp` 写入 header[13]）；每客户端 `ArrayBlockingQueue` + 发送线程；
  `tcpClients` / `tcpQueueFrames` 进 Status；hifi=stable：队列 256、`setTcpNoDelay(false)` + `setSendBufferSize(512K)`、`drainTo` 合批写。
- **UdpServer**（48800）：`recvLoop` 收 `WFAU` 心跳；`sendQ` + `sendLoop` 线程；`broadcast` 按 `payloadBytes` 分片（1200 / turbo 480）；
  `nextSeq` 每目标递增；心跳线程每 1s 发格式头、6s 超时移除。
- **HttpServer**（47801）：`/stream` → `sendStreamHeaders()`（`HTTP/1.1 200 OK` / `Content-Type: audio/wav` / `Connection: close`，**不发 Content-Length**）然后 WAV 头 + 流；
  编码不匹配 → **409**；`/stream.aac`、`/stream.opus` 存在但 PCM-only 下用不上。
  `SERVER_ID = "WiFiAudio/4.19"`（历史没跟着改，纯 cosmetic）。
- **Status**：`status.json` 字段（receiver/manager 会读）：`running, sampleRate, channels, bitrate, codec, mode, transport, tcpPort/httpPort/udpPort, clients, clientsList, bytesSent, uptimeSec, ip, lastError, mixerDrops, mixerQueueFrames, mixerDispatchUs, tcpClients, tcpQueueFrames, captureLatencyMs, recordBufferFrames, encoderFrames(已无), …`
- **Config**：读 `config.json`（`--config` 参数，默认 `/data/adb/modules/wifiaudio/config.conf` 回退 `/storage/emulated/0/WiFiAudio/config.json`）。
  字段：`enabled, mode, local_render, transport, tcp_port, http_port, pcm_rate, capture_call, auto_off_min`。
  `modeCode()` 返回 0/1/2（见 §2）。

### 5.2 接收端 `apps-android/receiver`

- **PlayerService.java**（前台服务）：
  - 连接 → 读 16B 头 → 视 header[13] 走 TCP 或 UDP；`mode = header[12]`
  - **TCP** → `PcmJitterBuffer`（内部类）：`ArrayDeque<byte[]>` + 队列帧数 `queuedFrames`；**预缓冲**到 `targetMs`；
    `adaptive` 时按欠载驱动调 target；**漂移伺服**：水位 > target+40ms 连续 2s → `dropSamples(rate/200)`（5ms）；
    `droppedFrames` / `underruns` / `currentMs` 等统计；`playLoop` 从 `pollChunk()` 取块 → `out.writePcmBytes`（AAudio）或 `sink.writePcm`（AudioTrack 阻塞节流）。
  - **UDP**：`TreeMap<Long, byte[]> jitter`，按 seq 排；`queuedMs` 水位；`targetMs` 收缩/回升；**4.22 补静音**：`seq > lastSeq+1` → 写 `missing * frame.length` 字节 0（≤1s）。
  - 缓冲档位：`computeBufferMs(buffer, mode)` / `udpBufferMs(buffer, mode)`：`low`→40/20、`high`→160/160、**mode1(turbo)**→40/20、**mode2(hifi)**→160/160、否则 80。
  - **AAudio（4.22 修过）**：`aaudio_jni.c` 的 capacity 从 `rate*(bufferMs+200)/1000`（默认 280ms → AAudio 自动涨到 180ms）**钳到 20–80ms**；`setBufferSizeInFrames(burst*4)` 保留返回值并 logcat tag `AaudioJNI`；
    Java 侧：AAudio 路径 `underruns` 只在 `outBufferMs() <= 2` 时计（且边沿计数），自适应/漂移伺服用 `queuedMs + outBufferMs()` 总水位；AudioTrack 路径保持原逻辑。
  - 其它坑：`AudioOut.writePcmBytes` 传的**帧数**必须是「采样数/声道数」；STATS/STATE 走 **StateListener 内存回调**（广播收不到）；`EXTRA_TRANSPORT` 固定 `auto`；URL 支持 `host` / `host:port` / `http://host:port/path`。
- **MainActivity.kt**（4.22 UI）：**Material 3**（`androidx.compose.material3.*`，`MaterialTheme(colorScheme=…)`；`MaterialExpressiveTheme` 在此 material3 构建里是 internal，用不了）；
  主题三态 `theme_mode`（`system` 默认 / `light` / `dark`，Preference 存 `wifiaudio_receiver_prefs` 之类）→ `dynamicDarkColorScheme/dynamicLightColorScheme`（API 31+，Monet 动态取色）否则 `darkColorScheme()/lightColorScheme()`；
  右上角按钮 🔄/☀️/🌙 循环切换。

### 5.3 管理器 `apps-android/manager`

- `RootShell.java`：`su` + base64 交互；`readConfig()/writeConfig()/service(start|stop|restart)/readStatus()/readFileBase64(log)`。
- 配置读写走 `wifiaudio.sh`（set-all 写 config.json）。
- **控制中心快捷磁贴** `WifiAudioTileService.java`（Java，api 24+）：`TileService`（manifest 声明 `QS_TILE` + `BIND_QUICK_SETTINGS_TILE`，exported=true；icon=@drawable/icon2，label="WiFiAudio 发射"）。
  点击切换发射端：stopped → 读 config.json 补 `enabled=1` → `wifiaudio.sh start`；running → `wifiaudio.sh stop` → `enabled=0`。
  状态（STATE_ACTIVE/INACTIVE/UNAVAILABLE，subtitle 显示 IP）通过 RootShell 读 `wifiaudio.sh status`，后台线程执行、主线程 `getQsTile().updateTile()`。
  ⚠️ 预构建 APK 是用 apktool 给原 APK 的 AndroidManifest 加 service + 把该类编成 `classes3.dex` 塞入后重新签名（无 Gradle 环境时）；正常 Gradle 构建会自动打进去。
- UI（4.22）：Material 3 + 同款三态主题 + Monet；仪表盘（IP/格式/采样率/比特率/模式-传输/端口/连接数/分发丢帧）；
  「🔊 音频设置」采样率 / 本地声音 / 蜂窝通话捕获；「🌐 模式与网络」**模式三选**（⚖均衡 / ⚡极致低延迟 / 🎵极致高音质）+ 传输协议（仅均衡生效）+ 端口；
  保存配置、服务日志、重启服务、更新检测横幅。
  ⚠️ `config 修改必须用 setCfg()`（JSONObject 原地改不触发 Compose 重组）。

### 5.4 模块（`wifiaudio/module/`）

- **纯 KernelSU 形态**（4.21 起）：没有 `META-INF/update-binary`、没有 `install.sh`、没有 `common/`（`service.sh` 在根）。
- `customize.sh`（KSU installer 会 source）：`set_perm_recursive` + 权限；若 `KSU_HAS_HOT_INSTALL=true` → `export MODULE_HOT_INSTALL_REQUEST=true` + `export MODULE_HOT_RUN_SCRIPT=hotinstall.sh` ⇒ **KSU 会立即替换模块目录并执行 hotinstall.sh（不用重启）**。
- `hotinstall.sh`：读 `/storage/emulated/0/WiFiAudio/capture.pid`，若在跑 → `wifiaudio.sh stop` → sleep 1 → `start`（start 是 `setsid nohup app_process … &`，很快返回）；没在跑就什么都不做。
- `service.sh`：**纯手动模式**——开机不启动任何进程。
- `bin/wifiaudio.sh`：`start|stop|restart|status|get|set|set-all|read-config`；
  `start` 要先 `enabled=1`；`/system/bin/app_process -Djava.class.path=$JAR /system/bin --nice-name=wifiaudio-capture com.wifiaudio.Main --config $CONFIG`。
- `presets/`：`balanced.conf / turbo.conf / hifi.conf / movie.conf`（WebUI 的系统预设）。
- `webroot/index.html`：KernelSU WebUI（三档模式按钮、传输协议、采样率等、状态、预设）。
- `sepolicy.rule`、`uninstall.sh`。

---

## 6. 构建（精确命令）

> 全部在 `/workspace/wifiaudio-github` 下；**一条 shell 调用里同步跑完**。

```bash
# ① 发送端 jar（javac → jar → d8 → module/bin/wifiaudio.jar）
cd /workspace/wifiaudio-github/wifiaudio/server && bash build.sh

# ② 模块 zip（→ wifiaudio/wifiaudio-ksu-v3.9.zip；文件名历史遗留）
cd /workspace/wifiaudio-github/wifiaudio && bash build_module.sh

# ③ 两个 App（Gradle）
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 PATH=$JAVA_HOME/bin:$PATH
# Android SDK 37.2 + build-tools 37 在 /workspace/tc/sdk；aapt2 包装器 /workspace/tc/aapt2
export ANDROID_HOME=/workspace/tc/sdk GRADLE_USER_HOME=/workspace/gradle_home
cd /workspace/wifiaudio-github/apps-android && \
  /workspace/tc/gradle-9.9.3/bin/gradle :receiver:assembleRelease :manager:assembleRelease \
  --console=plain --no-daemon
# 产物: apps-android/{receiver,manager}/build/outputs/apk/release/*-release.apk

# ④ 收集到 /workspace/release/
cd /workspace/wifiaudio-github && \
  cp apps-android/receiver/build/outputs/apk/release/receiver-release.apk /workspace/release/WifiAudioReceiver.apk && \
  cp apps-android/manager/build/outputs/apk/release/manager-release.apk   /workspace/release/WifiAudioManager.apk && \
  cp wifiaudio/wifiaudio-ksu-v3.9.zip /workspace/release/wifiaudio-ksu.zip
```

校验版本：`qemu-x86_64 -L /workspace/toolchain/x86root /workspace/android-sdk/build-tools/35.0.0/aapt dump badging <apk> | head -1`（应看到 `versionCode='428' versionName='4.28'`）；`unzip -p wifiaudio-ksu.zip module.prop` → `v3.12 / 312`。

### JNI 重新编译（改 `wifiaudio/server/jni/aaudio_jni.c` 后）

```bash
BIN=/workspace/android-sdk/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin
SYS=/workspace/android-sdk/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/sysroot
export QEMU_LD_PREFIX=/workspace/toolchain/x86root
cd /workspace/wifiaudio-github/wifiaudio/server/jni

# arm64
qemu-x86_64 $BIN/clang --target=aarch64-linux-android26 -O2 -fPIC -c -fintegrated-cc1 \
    aaudio_jni.c -o /tmp/aaudio_arm64.o
qemu-x86_64 $BIN/ld.lld -m aarch64linux -shared -o /tmp/libwifiaudio_aaudio.so \
    /tmp/aaudio_arm64.o -L$SYS/usr/lib/aarch64-linux-android/26 -laaudio -llog -lc -lm -ldl
# ⚠️ 必须带 -llog -lc -lm -ldl（手动 ld.lld 不会自动加）：
#   4.22 的 aaudio_jni.c 用到了 __android_log_print，缺 -llog 会导致 dlopen
#   "cannot locate symbol __android_log_print"；缺 -lc 则 "cannot locate symbol calloc"。
#   两者都会让 System.loadLibrary 失败 → AaudioNative.open 抛 UnsatisfiedLinkError → 连接后闪退。

# armv7
qemu-x86_64 $BIN/clang --target=armv7a-linux-androideabi26 -O2 -fPIC -c -fintegrated-cc1 \
    aaudio_jni.c -o /tmp/aaudio_armv7.o
qemu-x86_64 $BIN/ld.lld -m armelf_linux_eabi -shared -o /tmp/libwifiaudio_aaudio_v7.so \
    /tmp/aaudio_armv7.o -L$SYS/usr/lib/arm-linux-androideabi/26 -laaudio -llog -lc -lm -ldl

# 拷到各处
cp /tmp/libwifiaudio_aaudio.so    wifiaudio/server/jni/libwifiaudio_aaudio.so
cp /tmp/libwifiaudio_aaudio_v7.so wifiaudio/server/jni/libwifiaudio_aaudio_v7.so
cp /tmp/libwifiaudio_aaudio.so    apps-android/receiver/src/main/jniLibs/arm64-v8a/libwifiaudio_aaudio.so
cp /tmp/libwifiaudio_aaudio_v7.so apps-android/receiver/src/main/jniLibs/armeabi-v7a/libwifiaudio_aaudio.so
```
⚠️ **必须** `-fintegrated-cc1`（qemu 下 clang 不能 exec `clang-18 -cc1`）；链接单独用 `ld.lld`。
（x86_64 rootfs 里要有 libz1g，否则 clang 起不来。）

---

## 7. 版本号 & 发布

### 改版本号要动的地方（App 端统一！）

- `apps-android/receiver/build.gradle.kts` → `versionCode = 428` / `versionName = "4.28"`（manager 同步）
- `apps-android/manager/build.gradle.kts` → 同上
- `wifiaudio/module/module.prop` → `version=v3.11` / `versionCode=311`（独立版本线）
- `PROJECT.md`、`README.md`（版本历史）、`release/使用说明.txt`、`upload_release.sh` 默认 TAG
- ⚠️ App 启动时会拿 `releases/latest` 的 tag_name 和自身 versionName 比 → **接收端/管理器必须一致**

### 发布（GitHub）

- 仓库：https://github.com/SingGoPlay/wifiaudio （公开）
- 本地是 `orange`/token 的 remote（**token 不入库、不写进文件，找用户要**）
- 流程：
  ```bash
  cd /workspace/wifiaudio-github
  # 0. 把 /workspace/release 的 4 个产物放回仓库 release/（upload_release.sh 从 repo 的 release/ 取）
  cp /workspace/release/*.apk /workspace/release/wifiaudio-ksu.zip release/ && cp /workspace/release/使用说明.txt release/
  git add -A && git commit -m "v4.22: ..."
  git push origin master
  QEMU_LD_PREFIX=/workspace/toolchain/x86root GH_TOKEN=<token> bash upload_release.sh v4.22 "说明"
  ```
- `upload_release.sh` 会：用 aapt 校验 APK versionName==tag（**防呆，之前踩过传旧包**）→ 打 tag+push → 建/复用 Release → 删同名旧资产 → 上传 → 比对 sha256 digest。
- 当前已发布：**v4.28**（https://github.com/SingGoPlay/wifiaudio/releases/tag/v4.28 ，安装包使用 Moyle 签名）。

---

## 8. 已知问题 / 待办

1. ~~v4.22 未提交未发布~~ → 已提交并发布（2026-12-17，commit 5640f3f，Release v4.22）。
2. **4.20 的 UI 功能没搬回 4.18 Kotlin 源码**：诊断面板、延迟分解、连接预设、内置测试音、AAudio 容错回退等（`CHANGES_4.18_to_4.20.md` 里有清单）。
3. **turbo / hifi 与 AAudio 修改都没真机验证**（4.22 构建完成后没上机）。AAudio 原生库链接问题已在 2026-12-17 修复并本机验证（见下）。4.23 的管理器磁贴已本机验证（启停逻辑 + 图标资源加载）。
4. 4.22 换 M3 后：Hero 卡 `cardColors(containerColor=…)` 没显式给 contentColor，某些文字对比度可能要调。
5. 历史遗留：丢帧 crossfade；`HttpServer.SERVER_ID` 还是 4.19。
   - **2026-12-17 移除**：发声器 App（`tone/`、`WifiAudioTone.apk`）已彻底删除，构建/发布脚本不再包含它；接收端内置 1kHz 测试音仍保留。
   - **2026-12-17 修复**：v4.22 `libwifiaudio_aaudio.so`（arm64/v7）链接时漏了 `-llog -lc -lm -ldl`，导致 `System.loadLibrary` 失败（`cannot locate symbol "__android_log_print"` / `"calloc"`）→ 选 AAudio 输出时连接成功后 `AaudioNative.open` 抛 `UnsatisfiedLinkError` 闪退。已用 NDK r27c 按 §6 命令重链（新增 `-llog -lc -lm -ldl`），并同步替换 `jniLibs` / `server/jni` / `release/*.apk`；Java 侧补了 `AaudioNative.isLoaded()` + 异常回退。
   - 注意：已装旧版接收端的设备需要**卸载后重装**（APK 重新签名，签名不一致无法覆盖安装）。
   - **2026-12-24（v4.28）精简与整合**：
     - **michook 并入管理器 App**：`apps-android/michook` 删除，`MicHook/MicStream` 移到 `manager/.../manager/mic/`（包名 `com.wifiaudio.manager.mic`），管理器 manifest 加 `xposedmodule/xposeddescription/xposedminversion`，`assets/xposed_init` = `com.wifiaudio.manager.mic.MicHook`，`libs/xposed-api-82.jar` 为 compileOnly；管理器两套界面新增「虚拟麦克风」说明卡；不再单独发布 `WifiAudioMicHook.apk`。
     - **删除死代码（约 6,600 行，代码量 16,156 → 9,504 行，-41%）**：旧 Java 接收端 `wifiaudio/receiver/`、旧管理器 `wifiaudio-manager/`、`audiotest/`、`build_all.sh`、`aac.aac`、`opus.opus`，接收端 4.18 遗留解码类（AacDecoder/OpusDecoder/AsyncHardDecoder/SoftDecoderEngine/DecoderEngine）及 PlayerService 中的编码流分支/ADTS 解析/解码器创建；`libwifiaudio_aac_decode.so`、`libwifiaudio_opus_decode.so`（arm64/v7）与 server/jni 旧编码 .so/.o/源码；接收端 APK 13.4MB → 11.0MB。
     - **修复主线程阻塞 bug**：`PcmRecorder.endSession()` 原来在主线程用 `CountDownLatch.await(1500ms)` 等待封口（断开服务最坏卡主线程 1.5 秒），改为非阻塞发封口信号（写线程异步封口），另提供 `endSessionBlocking(timeoutMs)` 供后台线程/测试使用。
     - **录制写入优化**：`PcmRecorder` 写入改用 8192B 复用缓冲池（`writePool`），避免每个音频包 new byte[]；队列满丢包日志改为首次 + 每 1MB 记一次（原取模判断会漏报/重报）。`PlayerService.stopPlayback()`（主线程调用）不再阻塞等录制封口。
     - **管理器轮询合并 su 调用**：`RootShell.readStatusAndLog()` 一次 su 同时取 status.json 和 capture.log（以前每 3 秒起两次 su 进程），`ManagerModel.refresh` 改用该接口。
     - **协议解析/ WAV 工具抽纯函数**：新增 `Protocol.java`（16 字节 WFAU 头解析/codec/mode 名称）、`WavUtil.java`（44 字节 WAV 头、分段字节、文件名）；`PlayerService.connectAndPlay` 与 `PcmRecorder` 改用它。
     - **属性测试（9 个，JUnit4，JVM 单测 `gradle :receiver:testDebugUnitTest :manager:testDebugUnitTest` 全过）**：`WavProtocolPropertyTest`（WAV 头字段对任意 rate/ch/长度的一致性与 32 位上限钳制、分段字节单调且帧对齐且 ≤MAX、文件名去重、协议头随机字段 round-trip、非法头/通道回退）、`VersionPropertyTest`（版本比较）、`MicStreamTest`（47804 握手与字节顺序无损、无数据非阻塞返回 0、关闭后 -1、连接失败返回 false 回退硬件麦）；`tools/check_aaudio_deps.sh` 断言 aaudio .so 的 NEEDED 包含 libaaudio/liblog/libc/libm/libdl 且导出 `Java_com_wifiaudio_AaudioNative_open`（v4.22 闪退回归）。

   - **2026-12-24（v4.27）虚拟麦克风（方案 A）**：接收端可把本机麦克风经 WiFi 实时回传给发射端，发射端 App 的 `AudioRecord` 输入改由网络麦克风提供（硬件麦克风不再使用；接收端不在线时自动回退）。
     - 发射端服务 `MicServer.java`：上行 TCP `tcp_port + 3`（默认 47803），协议头 16 字节 WFAU（rate、channels 1/2、bits 16）+ 连续 PCM16；环形缓冲 2 秒单声道 48k 样本；本机拉流端口 `127.0.0.1:47804`（请求 12 字节 `WFMC` + rate LE + channels + bytes=2 + 2 保留；在线回 16 字节 WFAU 头并按请求 rate/channels 实时输出 20ms 一包，不在线回 `NOAU` 立即断开，上行超时 1.5s 或断开时踢掉所有本地拉流让 App 回退）。status.json 新增 `micUplink` / `micClients`。
     - 接收端 `PlayerService`：新增 `ACTION_SET_MIC` / `EXTRA_MIC`（CONNECT 也带）；`micUplinkLoop` 用 `AudioRecord(VOICE_COMMUNICATION, 48000/16000 回退, 单声道, PCM16)` + 尽力开启 `AcousticEchoCanceler`，20ms 一包写给发射端 `tcp_port + 3`；断开/关闭/重连自动停止重试。manifest 增加 `RECORD_AUDIO`、`FOREGROUND_SERVICE_MICROPHONE`，服务声明 `foregroundServiceType="mediaPlayback|microphone"`；Miuix 与 M3E 界面新增「麦克风 → 麦克风转发」开关（`mic_enabled`，运行时申请录音权限）。
     - 新增 Xposed/LSPosed 模块 `apps-android/michook`（`WifiAudioMicHook.apk`，包名 `com.wifiaudio.michook`，使用 `libs/xposed-api-82.jar` 仅编译期依赖）：`MicHook` 在已选作用域的 App 进程里 hook `android.media.AudioRecord` 的 `startRecording/stop/release/getRecordingState/read` 全部重载（byte[]/short[]/ByteBuffer/float[]，含/不含 readMode）；`MicStream` 连 47804 拉流、有界队列（64KB）+ 阻塞/非阻塞读取；连接失败或流断了自动切回原 `startRecording`（`XposedBridge.invokeOriginalMethod`）。InfoActivity 里显示启用步骤与 Xposed 状态。
     - 本项目环境无 LSPosed 测试条件，本机按用户要求未安装测试；只做了发射端 `MicServer` + `MicStream` 的桌面 JVM 离线协议测试（48k 上行 → 16k 拉流 RMS/频率正确、无上行回 NOAU、stop 后不回退）。真机效果需在测试机验证。模块 v3.12（312）。
   - **2026-12-24（v4.26）**：接收端新增 PCM 录制为 WAV：`PcmRecorder.java`（有界队列 + 独立 `pcm-recorder` 线程，按从开始录制起每 N 分钟分段，封口时回写 RIFF/data 长度，MediaStore 写入公共目录 Music/WiFiAudio（API 29+ IS_PENDING；API 26–28 直接写公共目录，需 `WRITE_EXTERNAL_STORAGE`，manifest maxSdkVersion=28））。录制内容为网络收到的原始 PCM（TCP 在 `playPcmStream` 的 `in.read` 后、UDP 在 `playUdp` 收到新 seq 的 payload 后调用 `recordPcm`；UDP 丢包补静音/重复包不写入）；PlayerService 新增 `ACTION_SET_RECORDING`（`EXTRA_RECORD`、`EXTRA_RECORD_MINUTES`），CONNECT 也带这两个 extra；断开/停止时 `endSession` 封口当前文件。界面（Miuix 与 M3E 两套）在「录制」分组里提供录制开关、预设分段 1/5/15/30/60 分钟 + 自定义 1–360 分钟（`record_enabled` / `record_minutes` / `record_custom` 存 prefs）。已在本机验证 TCP/UDP 录制、1 分钟自动分段（60.01s/文件）与开关停止封口，Python `wave` 校验文件头正确。版本号 4.26（426）。
   - **2026-12-23（v4.25）**：两个 App 各拆成「共享逻辑 + 两套界面」四个/六个文件：`MainActivity.kt`（入口、`AppState`/`FormState` 或 `ManagerModel`、业务函数）+ `*MiuixScreen.kt`（Miuix 界面）+ `*M3eScreen.kt`（Material 3 Expressive：`MaterialExpressiveTheme`、`MediumFlexibleTopAppBar`、`MaterialTheme.shapes.large` 卡片、`AlertDialog`、`SnackbarHost`，色板 API 31+ 走动态取色否则 `expressiveLightColorScheme()`/`darkColorScheme()`；1.5.0 没有 `expressiveDarkColorScheme`，深色用 `darkColorScheme()`）。外观设置里「界面风格」下拉切换，`ui_style` 存 prefs，切换即重组到另一套界面。接收端「实时状态」移到最上方，状态点/文字按 `AppState.linkState` 着色：播放=绿、连接失败=红、连接中=主色、未连接=灰。版本号 4.25（425）。
   - **2026-12-23（v4.24）**：两个 App 界面按 `miuix-guidelines` / `miuix-components` 技能重写为 Miuix 0.9.5-rc06 组件（Scaffold + TopAppBar + SmallTitle + Card + *Preference / OverlayDialog / Snackbar），界面中文去掉括号注释和 AI 腔；构建链升级 AGP 9.5.3 / Gradle 9.9.3 / Kotlin 2.5.0 / compileSdk 37.2 / JDK 21；版本号 4.24（424）。
   - **2026-12-22（v4.23）**：版本号 4.22→4.23（423）；管理器磁贴图标改为自定义 `res/drawable-xxhdpi/tile_icon.png`（来自工作区「磁贴开关.png」裁边转 144px 透明底黑字 mask，系统运行时按状态着色）；`WifiAudioTileService` 用 `getIdentifier("tile_icon","drawable",pkg)` 取图标并回退 `icon2`。
   - **2026-12-22**：管理器新增控制中心快捷磁贴 `WifiAudioTileService`（一键启停发射端）；预构建 Manager APK 用 apktool 补 manifest + classes3.dex 后以 Moyle 重签。ColorOS 屏蔽了 adb 的 `cmd statusbar add-tile` / `sysui_qs_tiles` 写入，磁贴需用户在控制中心编辑页手动添加；首次点击时 KernelSU 会弹一次 Root 授权。
6. 想做的方向：液态玻璃（Mochi / Haze 模糊）、更多 M3 Expressive 细节。

---

## 8.5 隐式不变量（审查结果）

| 不变量 | 状态 |
|---|---|
| 16 字节 WFAU 头 magic 必须为 `WFAU`，rate 小端，channels 0 回退 2，codec 0=PCM | 已测（WavProtocolPropertyTest） |
| TCP 头之后是裸 PCM；UDP 包 = 4 字节大端 seq + payload ≤1200B；格式头每 1s 重发、6s 无心跳踢出 | 代码审查通过（未做 JVM 属性测试，需真机/假发送端集成） |
| WAV 头 RIFF 长度 = 36+data（≤0xFFFFFFFF），data 长度 ≤0xFFFFFFFF，byteRate=rate*ch*2，blockAlign=ch*2 | 已测（随机 500 组） |
| 录制分段字节 = rate*ch*2*N*60 且 ≤ MAX_DATA_BYTES(0xF0000000)、按帧对齐 | 已测 |
| 录制文件名同一秒内不重名（追加 `_2`…） | 已测 |
| `PcmRecorder.endSession()` 不在主线程阻塞（v4.28 修复）；封口异步完成 | 已改代码 + 结构审查 |
| 录制每包写入必须拷贝（网络缓冲复用）且在队列满/失败路径都要归还缓冲池，避免泄漏 | 已代码审查（write 路径全部 recycle，openSink 失败分支已补 recycle） |
| aaudio .so 的 NEEDED 必须含 libaaudio/liblog/libc/libm/libdl，JNI 入口符号必须存在 | `tools/check_aaudio_deps.sh` 校验通过（v4.22 回归） |
| AAudio 打开失败/原生库未加载时回退 AudioTrack，不抛 UnsatisfiedLinkError | Java 侧 `AaudioNative.isLoaded()` + try/catch（代码审查；需真机注入失败场景才能验证） |
| 版本号三处（receiver/manager/build.gradle.kts、module.prop、用 git tag）一致：4.28/428、v3.12/312 | 构建产物 aapt badging + unzip module.prop 已核对 |
| `isNewer(latest, current)` 仅在 latest 数值更大时为真，tag 可带 v 前缀 | 已测 |
| `MicStream.readBytes` 单次返回整帧、顺序无损；关闭/停止后返回 -1 触发 AudioRecord 回退 | 已测（MicStreamTest） |
| `MicStream` 连接失败/发射端回 `NOAU` 时必须回退硬件麦克风（不劫持录音） | 已测（connectFailureReturnsFalse）；NOAU 逻辑在 MicStream.startNetwork 中读取前 4 字节判断 |
| 管理器状态轮询一次 su 调用同时取 status + log，分隔符 `__WFA_DELIM__` 不破坏 JSON（status 截到分隔符前） | 代码审查（RootShell.readStatusAndLog） |
| 录制/上行/play 线程停止后必须释放 AudioRecord/Socket，避免麦克风被占用(绿点不消) | 代码审查：micUplinkLoop finally release/close；PcmRecorder 无原生资源 |
| 反例记录：`WavUtil.wavHeader` 对 data>0xFFFFFFFF 会钳制到最大值（RIFF 不再是 36+data），录音实际受 MAX_DATA_BYTES 限制不会触发 | 测试已覆盖该钳制分支 |
| 反例记录：AudioRecord hook 只覆盖 `AudioRecord.read/startRecording/stop/release/getRecordingState`，不覆盖 MediaRecorder / AAudio 原生录音 / 基带电话 | 文档已注明，属能力边界而非 bug |

## 9. 给新 AI 的提醒

1. 先读本文件 → 目标模块源码 → 再动手。
2. 沙箱特制（qemu / aapt2 wrapper / android-37.0 / Gradle 路径 / 同步构建）——**别动**。
3. **协议 / 三端版本号一致性 / 三档 mode 码** 都是踩过坑的，改前先确认。
4. 改完 **构建** → 产物放 `/workspace/release/` → 告知用户 → 用户真机验证。
5. 有 95% 把握再动工，没把握先问；**不要随意重构**。
6. v4.22 已发布；后续版本是否提交/发布听用户的。
