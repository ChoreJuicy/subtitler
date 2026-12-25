# 字幕君 · 技术架构与初步实现路线文档

> **文档状态**：待确认（总体开发确认基线）
> **版本**：v1.0
> **最后更新**：2026-12-25
> **关联文档**：[01-requirements.md](./01-requirements.md)（需求规格）｜[02-prd.md](./02-prd.md)（产品需求与交互）

---

## 1. 总体技术架构

### 1.1 端到端离线数据流水线

```mermaid
flowchart LR
    A["AudioRecord<br/>(AudioPlaybackCapture / MIC)<br/>16kHz 16bit Mono PCM"] --> B["RingBuffer<br/>(有界音频缓冲队列)"]
    B --> C["Silero VAD<br/>(sherpa-onnx)<br/>静音切分 / 尾静音 0.45~0.5s"]
    C --> D["Voice Segment Queue<br/>(有界, 满则丢弃最旧)"]
    D --> E["SenseVoice-Small int8<br/>(sherpa-onnx)<br/>自动语种 + ITN 标点"]
    E --> F{"语种与噪音过滤"}
    F -- "纯噪音 / BGM / 空" --> X["丢弃"]
    F -- "中文 <|zh|>" --> H["Subtitle Formatter<br/>(限 2 行 / 6s 淡出)"]
    F -- "英语 <|en|> / 日语 <|ja|>" --> G["HY-MT1.5-1.8B Q4_K_M<br/>(llama.cpp JNI)<br/>纯中文输出"]
    G --> H
    H --> I["WindowManager Overlay<br/>(TYPE_APPLICATION_OVERLAY)<br/>锁穿透 / 横竖屏比例自适应"]
```

### 1.2 线程与背压模型

为保证看片流畅、不拖垮视频解码、不越看越滞后，流水线拆分为 4 个职责清晰的执行域：

| 执行域 | 负责任务 | 并发与背压策略 |
| :--- | :--- | :--- |
| **采集线程（高优先级）** | 从 `AudioRecord` 循环读取 16kHz Mono PCM，写入环形缓冲并统计 RMS 静音能量 | 阻塞读取、严禁在采集线程做推理或分配大对象；检测连续 5 秒 RMS ≈ 0 时触发 DRM 静音提示事件。 |
| **ASR 工作线程（单线程）** | 按固定窗长（`512` samples）喂给 `Silero VAD`，切出完整语音段后调用 `SenseVoice-Small` 解码 | 内部 `numThreads = 2~4`（真机实测寻优，避免抢占视频硬解）；产出文本后过滤非语音事件标签。 |
| **翻译工作线程（单线程）** | 从容量为 `1~2` 的待翻译队列取句，调用 `llama.cpp` 执行 `HY-MT1.5-1.8B` 推理 | **拥塞丢弃最旧策略（`DROP_OLDEST`）**：保证永远优先翻译刚说完的句子；新句到达可按需中断已过时的超长生成。 |
| **主线程（UI）** | 悬浮窗渲染、淡入淡出动画、手势拖拽、通知栏与主页状态更新 | 通过 `StateFlow` 接收格式化后的字幕与状态，禁止任何阻塞 I/O 或 JNI 推理。 |

---

## 2. 技术栈与核心组件选型

### 2.0 GitHub 开源参考项目（编码前调研）

| 仓库 / 路径 | 核心栈与能力 | 本项目借鉴点与取舍 |
| :--- | :--- | :--- |
| `R-Dilipkumar/LiveSub-Offline-Translator` | Kotlin + Compose + `sherpa-onnx` + 悬浮窗 + ML Kit | 借鉴前台服务与悬浮层组织方式；**舍弃其依赖 GMS 的 ML Kit**，替换为本地 `HY-MT1.5-1.8B`。 |
| `k2-fsa/sherpa-onnx`（Android 示例与 Releases AAR） | `SileroVadModelConfig` + `Vad` + `OfflineSenseVoiceModelConfig` + `OfflineRecognizer` | 直接沿用官方模拟流式组合；CI 拉取固定版本 `sherpa-onnx-*.aar` 至 `app/libs/`。 |
| `ggml-org/llama.cpp`（`examples/llama.android` & `docs/android.md`） | `llama_model_load_from_file`、`llama_init_from_model`、`mmap`、ARM `dotprod` / KleidiAI | 借鉴精简 CMake 与 JNI 生命周期管理，不引入冗余跨平台框架。 |
| `tensai-app/llama.kt` / `botbahlul/Whisper-Live-Subtitle` | 轻量 Kotlin JNI 包装与视频流字幕防抖 | 借鉴精简 JNI 接口（`load / translate / cancel / release`）与字幕防闪烁经验。 |

| 层级 | 选型方案 | 选型理由 |
| :--- | :--- | :--- |
| **语言与 UI 框架** | Kotlin + Jetpack Compose（主界面/模型页）+ 原生 View 轻量悬浮窗（`WindowManager`） | 主界面开发效率高；悬浮字幕条用原生 `TextView` / 轻量布局直接挂 `WindowManager`，在第三方视频 App 全屏上叠加时内存更省、掉帧更少。 |
| **SDK 与 ABI** | `minSdk = 29`（Android 10），`targetSdk = 35/36`（适配 Android 16+），**仅 `arm64-v8a`** | `AudioPlaybackCaptureConfiguration` 要求 API 29+；仅保留 `arm64-v8a` 将 APK 体积压在 45MB 以内。 |
| **语音检测与识别** | **`sherpa-onnx`** Android 预编译 AAR（`Silero VAD` + `SenseVoice-Small int8`） | 纯离线无 GMS 依赖、非自回归架构在手机 CPU 上极快（单句 0.1~0.3s）、原生覆盖中/英/日自动语种识别与声学事件标签、提供现成 Kotlin API。 |
| **离线翻译推理** | **`llama.cpp`** 通过 Android NDK + CMake 编译为本地 JNI 动态库 | 开启 ARMv8.2/v9（`dotprod` / `i8mm`）指令加速，通用加载标准 `.gguf` 文件，既能跑 `HY-MT1.5-1.8B Q4_K_M` 也方便未来无痛替换其他模型。 |
| **模型与存储** | 应用私有目录（`context.filesDir/models/`）+ Android SAF 导入 + OkHttp 断点续传（仅模型管理页主动下载时使用） | 不申请广域存储权限；推理阶段完全不触发网络请求。 |

### 2.1 模型文件清单

| 组件 | 推荐文件 | 预估体积 | 来源/用途 |
| :--- | :--- | :--- | :--- |
| 语音活动检测 | `silero_vad.onnx` | ~2 MB | `k2-fsa/sherpa-onnx` 官方发布 |
| 语音识别 | `model.int8.onnx` + `tokens.txt`（`SenseVoice-Small` `zh-en-ja-ko-yue`） | ~230 MB | `csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-*` |
| 离线翻译 | `HY-MT1.5-1.8B` `Q4_K_M` `.gguf` | ~1.1 GB | `tencent/HY-MT1.5-1.8B` 官方量化或社区标准 GGUF |
| **合计** | — | **~1.35 ~ 1.4 GB** | 严格低于 1.5 GB 预算 |

---

## 3. 翻译 Prompt 规范与上下文策略

### 3.1 官方中文翻译提示词模板

已核实 `tencent/HY-MT1.5-1.8B` 官方 ZH ⇄ XX 模板（目标语言须使用中文全称 `中文`）：

```text
将以下文本翻译为中文，注意只需要输出翻译后的结果，不要额外解释：
{source_text}
```

### 3.2 推理参数与输出清洗

| 参数/策略 | 初始建议值 | 说明 |
| :--- | :--- | :--- |
| 采样策略 | `temperature = 0.1`（或接近 greedy，`top_p = 0.9`，`repeat_penalty = 1.05`） | 压制幻觉与多余解释，保证口语翻译稳定一致 |
| `max_tokens` | `128`（短片单句上限） | 避免异常循环输出拖慢流水线 |
| `n_ctx` | `512`（默认单句模式） | 极大降低 KV Cache 内存开销，加快预填充速度 |
| `n_threads` | `4`（M3 阶段在真我 GT8 Pro 上对比 `2 / 4 / 6` 实测） | 平衡翻译速度、视频解码帧率与发热 |
| 后处理清洗 | 去掉首尾空白、换行折叠、拦截偶发前缀（如“翻译：”/引号包裹） | 确保悬浮窗仅展示干净的纯中文台词 |

### 3.3 语种分流与上下文策略

1. **语种分流**：
   - `SenseVoice` 解码结果包含语种标记（`<|zh|>`、`<|en|>`、`<|ja|>` 等）与事件标记（`<|BGM|>` 等）。
   - 若手动锁定「英语」或「日语」，则将 `senseVoice.language` 设为 `"en"` / `"ja"`；默认 `"auto"`（空字符串）。
   - 仅当剥离标签后仍有有效文本，且语种为非中文时，才送入 `HY-MT1.5-1.8B`；判定为 `<|zh|>` 时直接送往字幕展示层。
2. **上下文滑窗策略**：
   - **默认首版采用单句极速模式**（最低首字延迟、最小 KV Cache）；
   - **M3 调优阶段**评估是否加入轻量可选上下文开关（仅将上一句极短中文译文/原文作为参考信息拼入 prompt，且需实测不会诱发模型复读或明显拖慢延迟）。

---

## 4. Android 15/16+（真我 GT8 Pro）关键系统适配设计

### 4.1 权限与 Service 声明（`AndroidManifest.xml`）

必需权限：
- `INTERNET`（**仅**用于用户在模型管理页主动点击国内镜像下载模型时使用，运行时推理零联网）
- `SYSTEM_ALERT_WINDOW`（全局悬浮字幕）
- `FOREGROUND_SERVICE`
- `FOREGROUND_SERVICE_MEDIA_PROJECTION`（系统内录模式专用）
- `FOREGROUND_SERVICE_MICROPHONE`（麦克风兜底模式专用）
- `RECORD_AUDIO`（麦克风兜底与 `AudioPlaybackCapture` 所需）
- `POST_NOTIFICATIONS`（Android 13+ 前台服务通知控制）

服务类型拆解（避免 Android 14+ `MissingForegroundServiceTypeException` 与权限混用报错）：
- **`AudioCaptureService`**：声明 `android:foregroundServiceType="mediaProjection|microphone"`，启动 `startForeground()` 时严格按**当前实际模式**传入对应的单一类型标志（内录传 `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`；麦克风传 `FOREGROUND_SERVICE_TYPE_MICROPHONE`）。

### 4.2 `MediaProjection` 严格调用顺序

Android 15/16 对令牌生命周期执行强校验，**必须严格按以下顺序执行**：

1. 通过 `MediaProjectionManager.createScreenCaptureIntent()` 发起**单次**系统授权弹窗（不可跨启动缓存复用令牌）；
2. 用户同意后，先启动前台服务并完成 `startForeground(id, notification, FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)`；
3. 调用 `mediaProjectionManager.getMediaProjection(resultCode, data)` 获取实例；
4. **必须先注册 `MediaProjection.Callback`**（传入 `Handler(Looper.getMainLooper())`），在 `onStop()` 中无条件执行停止 `AudioRecord`、移除悬浮窗、释放模型、`stopForeground()` 与 `stopSelf()`；
5. 构建 `AudioPlaybackCaptureConfiguration`：加入 `AudioAttributes.USAGE_MEDIA`、`USAGE_GAME`、`USAGE_UNKNOWN`；
6. 创建 `AudioRecord`（`16000 Hz` / `CHANNEL_IN_MONO` / `ENCODING_PCM_16BIT`）开始读取音频流。

> **麦克风兜底路径**：当用户选择「麦克风拾音」时，跳过步骤 1~5，直接以 `FOREGROUND_SERVICE_TYPE_MICROPHONE` 启动前台服务并使用 `MediaRecorder.AudioSource.MIC` 初始化 `AudioRecord`。

---

## 5. 规划的项目目录结构

遵循最小化分层原则，不引入过度抽象：

```text
D:\桌面\字幕君\
├── docs\                                 # 当前三份设计基准文档
│   ├── 01-requirements.md
│   ├── 02-prd.md
│   └── 03-implementation-roadmap.md
├── settings.gradle.kts                   # Gradle 工程根配置（待确认后创建）
├── build.gradle.kts
└── app\
    ├── build.gradle.kts                  # arm64-v8a / CMake / Compose / sherpa-onnx
    └── src\main\
        ├── AndroidManifest.xml
        ├── cpp\                          # llama.cpp 原生编译层（M3 接入）
        │   ├── CMakeLists.txt
        │   ├── llama_jni.cpp             # 精简 JNI 封装：load / translate / cancel / release
        │   └── third_party\llama.cpp\    # 固定版本子模块/源码
        └── java\com\zimujun\app\
            ├── MainActivity.kt           # 主页控制面板与模型管理导航（Compose）
            ├── ui\
            │   ├── HomeScreen.kt         # 主页控制面板
            │   ├── ModelsScreen.kt       # 模型导入/镜像下载/校验页
            │   └── PermissionGuide.kt    # 悬浮窗/通知/真我保活引导
            ├── service\
            │   ├── AudioCaptureService.kt # 前台服务与 MediaProjection/MIC 状态机
            │   ├── SubtitleTileService.kt # 快捷设置磁贴（P1）
            │   └── CaptureNotifier.kt    # 通知栏控制与状态更新
            ├── overlay\
            │   ├── SubtitleOverlay.kt    # WindowManager 悬浮条 + 小胶囊 + 锁穿透
            │   └── OverlayPrefs.kt       # 字号/透明度/横竖屏相对位置持久化
            ├── pipeline\
            │   ├── SubtitlePipeline.kt   # 环形缓冲 + 队列调度 + 拥塞丢弃 + 静音检测
            │   ├── AsrEngine.kt          # sherpa-onnx (Silero VAD + SenseVoice) 封装
            │   ├── MtEngine.kt           # llama.cpp JNI 封装 + Prompt + 清洗
            │   └── ModelStore.kt         # 模型路径、完整性校验、SAF 导入与镜像下载
            └── util\
                └── SubtitleFormatter.kt  # 纯中文清洗、事件标签过滤、2 行截断
```

---

## 6. 开发里程碑与阶段验收路线（M0 ~ M4）

### M0：环境与工程基线（前置确认）
- **当前本机环境摸底结果（已实测）**：
  - ✅ 已检测到 `OpenJDK 25.0.1`（Temurin）；
  - ❌ **尚未检测到** `ANDROID_HOME` / `ANDROID_SDK_ROOT`、Android SDK、NDK、CMake 与 `adb`（`%LOCALAPPDATA%\Android\Sdk` 不存在）。
  - ⚠️ **JDK 版本提醒**：不建议直接用 OpenJDK 25 驱动 Android Gradle Plugin（易出现 Gradle/AGP 兼容报错），推荐配置 **JDK 17 或 JDK 21** + Android SDK Command-line Tools（含 `platform-tools`、`build-tools`、`platforms;android-35/36`、`ndk;27.x`、`cmake`）。
- **构建方案已确认（B 方案）**：
  - 本地 `D:\桌面\字幕君` 保存全量 Gradle 工程、核心模块框架与源码；
  - 采用 **GitHub Actions 云端编译**（`ubuntu-latest` + JDK 17 + Android SDK/NDK r27+），自动拉取 `sherpa-onnx` AAR 与固定版本 `llama.cpp` 源码执行单元测试并打包 APK Artifact（后续如需本地直连调试可随时补装 SDK/adb）。
  - 详细分任务实现计划见：[2026-12-25-zimujun-implementation-plan.md](./superpowers/plans/2026-12-25-zimujun-implementation-plan.md)。
- **阶段交付**：搭建最小 Kotlin + Compose 工程与 GitHub Actions 流水线，完成全量核心模块代码并通过云端单元测试与 APK 构建。

### M1：音频采集与悬浮窗闭环（无 AI 骨架）
- 实现 `AudioCaptureService`（内录 + 麦克风兜底 + `MediaProjection.Callback` 安全回收）。
- 实现 `SubtitleOverlay`（拖动、收起胶囊、锁定穿透、边缘解锁锚点、横竖屏相对位置自适应）。
- 在悬浮条实时显示模拟文本 + 当前音频分贝/静音状态。
- **阶段验收**：在真我 GT8 Pro 第三方视频 App 横/竖屏下验证可捕获非零音频、锁穿透点击有效、锁屏/停止投射后干净退出不崩溃。

### M2：离线语音识别接入（VAD + SenseVoice）
- 集成 `sherpa-onnx` AAR，完成 `ModelStore`（先支持本地 SAF 导入，打通调试闭环）。
- 接入 `Silero VAD` + `SenseVoice-Small int8`，过滤 `<|BGM|>` 等非语音标签。
- 暂时将识别出的英语/日语原文与语种标签上屏调试。
- **阶段验收**：真机飞行模式播放英/日语短片，断句自然、ASR 推理 ≤ 0.3s、纯音乐不乱刷字。

### M3：离线翻译接入（`llama.cpp` + `HY-MT1.5-1.8B`）
- 配置 NDK + CMake 编译 `llama.cpp`（开启 ARMv8.2/v9 `dotprod`/`i8mm`），编写精简 `llama_jni.cpp`。
- 接入 `HY-MT1.5-1.8B Q4_K_M` GGUF 与官方中文提示词模板，切换为**仅显示纯中文**。
- 打通中文 `<|zh|>` 透传、拥塞丢弃策略与静音 6s 自动淡出。
- 实测对比 `n_threads = 2 / 4 / 6` 下的速度、功耗与视频流畅度，锁定默认参数。
- **阶段验收**：端到端离线延迟稳定在 0.6s ~ 1.5s，口语译文自然可读，无明显积压滞后。

### M4：实机打磨与稳定化
- 完善模型国内镜像一键下载（断点续传 + SHA256 校验）、真我后台保活引导与快捷设置磁贴（P1）。
- 在真我 GT8 Pro 执行连续 **30 分钟**观影压测（记录峰值 PSS 内存、温升、耗电与掉帧情况）。
- 产出签名/可安装的 Release APK（`≤ 45 MB`），逐条核销 [01-requirements.md](./01-requirements.md) 第 6 节验收清单。

---

## 7. 主要技术风险与缓解预案

| 风险项 | 影响程度 | 触发表现 | 缓解与兜底方案 |
| :--- | :--- | :--- | :--- |
| **DRM / App 禁内录** | 高 | 部分视频 App 主动禁止 `AudioPlaybackCapture`，内录持续得到全零静音 | 连续 5 秒检测到静音帧后，悬浮轻提示引导一键切换「麦克风拾音」外放兜底；不做 DRM 绕过。 |
| **长句/快语速导致延迟堆积** | 中 | 短片语速快，翻译来不及处理，字幕越来越滞后于画面 | VAD 设置合理的最长语音段上限（如 8~10s 强制切分）+ 待翻译队列 `DROP_OLDEST` 丢弃旧句，实时性永远优先。 |
| **`llama.cpp` Android NDK 编译与推理调优** | 中 | ARM 指令集编译报错、线程过多抢占视频硬解或发热偏高 | 固定经过验证的 `llama.cpp` commit 版本，关闭非必需特性（仅编译 CPU 推理核心），M3 实机对比线程数；必要时可预留 Vulkan/OpenCL 扩展位但首版优先稳定 CPU NEON/dotprod。 |
| **realme UI / ColorOS 后台查杀** | 中 | 切出观看 10~20 分钟后系统回收后台进程导致字幕消失 | 使用合法前台服务类型 + 严格控制总内存 ≤ 2.2 GB + 提供系统保活/电池优化一键引导页。 |
| **模型下载网络不稳（国内环境）** | 中 | 1.1 GB 大模型从 Hugging Face 直连失败或中断 | 优先配置国内可直连镜像（ModelScope 等）并支持断点续传，同时保留本地 SAF 文件导入作为零网络兜底。 |
| **本机尚未安装 Android 构建工具链** | 中 | 当前电脑无法直接编译 APK | M0 前与用户确认走「本地安装 SDK/NDK/JDK 17（或 Android Studio）」还是「GitHub Actions 云端编译」路线。 |
