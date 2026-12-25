# 字幕君（ZimuJun）纯离线悬浮字幕 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 构建一款 100% 纯离线、零 GMS、适配真我 GT8 Pro（Android 16+ / `arm64-v8a`）的 Android 全局悬浮纯中文字幕 App，全部核心模块框架与源码保存在本地 `D:\桌面\字幕君`，并通过 GitHub Actions（B 方案）云端编译产出可安装 APK。

**Architecture:** 采用「系统内录/麦克风兜底 (`AudioRecord`) → `Silero VAD` 静音断句 → `SenseVoice-Small int8` (`sherpa-onnx`) → `HY-MT1.5-1.8B Q4_K_M` (`llama.cpp` JNI) → `WindowManager` 悬浮纯中文条」单向有界流水线；所有状态机、标签清洗、DRM 静音检测、背压调度、模型校验与横竖屏坐标计算均抽离为纯 Kotlin 类，与 Android Framework 彻底解耦，确保可在无真机/无 SDK 的 CI JVM 上完成全量单元测试。

**Tech Stack:** Kotlin 2.0.x, AGP 8.7.x, Jetpack Compose (Material 3), Android `WindowManager` (`TYPE_APPLICATION_OVERLAY`), `MediaProjection` + `AudioPlaybackCaptureConfiguration`, `sherpa-onnx` Android 预编译 AAR, `llama.cpp` (Android NDK r27+ / CMake / JNI, `arm64-v8a`), OkHttp 4.x, JUnit 4 + Kotlinx Coroutines Test, GitHub Actions (`ubuntu-latest` + JDK 17 + Android SDK/NDK)。

**Spec:** `docs/01-requirements.md`, `docs/02-prd.md`, `docs/03-implementation-roadmap.md`

---

## GitHub 开源参考项目（已核实）

| 仓库 / 路径 | 核心栈与能力 | 本项目借鉴点与取舍 |
| :--- | :--- | :--- |
| `R-Dilipkumar/LiveSub-Offline-Translator` | Kotlin + Compose + `sherpa-onnx` + 悬浮字幕 + ML Kit | 借鉴前台服务 + 悬浮层 + `sherpa-onnx` 组织结构；**舍弃其依赖 GMS 的 ML Kit**，替换为本地 `HY-MT1.5-1.8B`（`llama.cpp`）。 |
| `k2-fsa/sherpa-onnx`（Android 示例与 Releases AAR） | 官方 Kotlin API：`SileroVadModelConfig` + `Vad` + `OfflineSenseVoiceModelConfig` + `OfflineRecognizer` | 直接沿用官方模拟流式组合方案；CI 自动从 Releases 拉取固定版本 `sherpa-onnx-*.aar` 至 `app/libs/`（`.gitignore` 忽略二进制）。 |
| `ggml-org/llama.cpp`（`examples/llama.android` & `docs/android.md`） | 现代 C API：`llama_model_load_from_file`、`llama_init_from_model`、`mmap`、ARM `dotprod` / KleidiAI | 借鉴精简 `CMakeLists.txt` 与 JNI 生命周期管理，不引入多余的聊天模板或跨平台封装。 |
| `tensai-app/llama.kt` / `botbahlul/Whisper-Live-Subtitle` | 轻量 Kotlin JNI 包装与实时视频字幕防抖 | 借鉴精简 JNI 桥接（`load / translate / cancel / release`）与长句防闪烁经验。 |

---

## Global Constraints

- 仅构建 `arm64-v8a`，`minSdk = 29`，`targetSdk = 35`（兼容 Android 16+ / 真我 GT8 Pro `RMX5200_17.0.2.300(CN01)`）。
- 100% 纯离线推理、零 GMS 依赖、推理期零联网、采集音频与识别/译文零落盘。
- 悬浮窗**仅显示纯中文**，最多 2 行，静音 **6 秒**自动淡出，锁定穿透态启用 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`。
- APK 体积 **≤ 45 MB**（大模型绝不打包进 APK，存放于 `context.filesDir/models/`，总计约 **1.4 GB**），运行时内存峰值 **≤ 2.2 GB**（PSS）。
- 端到端延迟目标 **0.6s ~ 1.5s**（VAD 尾静音默认 `0.45s ~ 0.5s`）；待翻译队列必须使用 `DROP_OLDEST` 防止积压滞后。
- Android 15/16+ 强约束：系统内录须按「单次授权 → `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` → `getMediaProjection()` → **先注册 `MediaProjection.Callback`** → 构建 `AudioPlaybackCaptureConfiguration` → 启动 `AudioRecord`」顺序执行；麦克风兜底独立使用 `FOREGROUND_SERVICE_TYPE_MICROPHONE`。
- 构建模式锁定 **B 方案**：本地 `D:\桌面\字幕君` 保存全量工程与核心模块代码；本机无 Android SDK/NDK/adb 且仅装有 `OpenJDK 25.0.1`，所有编译与单元测试通过 **GitHub Actions**（`ubuntu-latest` + JDK 17 + Android SDK/NDK）执行 `./gradlew testDebugUnitTest assembleDebug` 并产出 APK Artifact。

---

## Review Focus

1. **`LOADING_MODELS` 或 `PAUSED` 状态下触发锁屏 `MediaProjection.Callback.onStop()`**：状态机必须无条件流转至 `STOPPING → IDLE`，不得卡死在加载或暂停态（归属 Task 2）。
2. **连续 5 秒全零静音触发 DRM 提示后**：只要重新出现有效声音或切换至 `MICROPHONE` 音频源，提示标志必须立即清除并重置静音计时器（归属 Task 3）。
3. **`SenseVoice` 输出混合多层标签或纯噪音**：遇到如 `<|ja|><|NEUTRAL|><|BGM|><|withitn|>こんにちは`、纯 `<|Laughter|>`、空白/纯标点时，清洗器必须准确识别语种 `JA` 并拦截空文本/纯事件，不送入翻译引擎（归属 Task 2）。
4. **快语速导致翻译队列拥塞**：翻译消费慢于生产时，有界队列必须按 `DROP_OLDEST` 丢弃最旧未翻译句，始终保留最新一句并最终渲染最新译文（归属 Task 3）。
5. **竖屏切横屏（宽高互换 + `WindowInsets` 变化）**：按相对比例 `(rx, ry)` 映射的悬浮字幕坐标与边缘解锁锚点必须严格钳制在当前可用安全区内，不得越界（归属 Task 5）。

---

## File Map

```text
.gitignore
.github/workflows/android-build.yml
settings.gradle.kts
build.gradle.kts
gradle/libs.versions.toml
gradle.properties
app/build.gradle.kts
app/proguard-rules.pro
app/src/main/AndroidManifest.xml
app/src/main/res/values/strings.xml
app/src/main/res/values/themes.xml
app/src/main/cpp/CMakeLists.txt
app/src/main/cpp/llama_jni.cpp
app/src/main/java/com/zimujun/app/
  model/SubtitleModels.kt
  pipeline/ServiceStateMachine.kt
  pipeline/SilenceDetector.kt
  pipeline/EnginePorts.kt
  pipeline/SubtitlePipeline.kt
  pipeline/ModelSpec.kt
  pipeline/ModelStore.kt
  pipeline/ModelDownloader.kt
  pipeline/SherpaAsrEngine.kt
  pipeline/LlamaMtEngine.kt
  util/SubtitleFormatter.kt
  overlay/OverlayPositionCalculator.kt
  overlay/OverlayPrefs.kt
  overlay/SubtitleOverlay.kt
  service/CaptureNotifier.kt
  service/AudioCaptureService.kt
  service/SubtitleTileService.kt
  ui/HomeScreen.kt
  ui/ModelsScreen.kt
  ui/PermissionGuide.kt
  MainActivity.kt
app/src/test/java/com/zimujun/app/
  pipeline/ServiceStateMachineTest.kt
  pipeline/SilenceDetectorTest.kt
  pipeline/SubtitlePipelineTest.kt
  pipeline/ModelStoreTest.kt
  util/SubtitleFormatterTest.kt
  overlay/OverlayPositionCalculatorTest.kt
```

---

### Task 1: Gradle Android 工程脚手架、Git 初始化与 GitHub Actions B 方案流水线

**Files:**
- Create: `.gitignore`
- Create: `settings.gradle.kts`
- Create: `build.gradle.kts`
- Create: `gradle.properties`
- Create: `gradle/libs.versions.toml`
- Create: `app/build.gradle.kts`
- Create: `app/proguard-rules.pro`
- Create: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/res/values/strings.xml`
- Create: `app/src/main/res/values/themes.xml`
- Create: `.github/workflows/android-build.yml`

**Interfaces:**
- Consumes: 无（根基工程）
- Produces: 可在 GitHub Actions 上执行的 Gradle 工程（包名 `com.zimujun.app`，`minSdk = 29`，`targetSdk = 35`，`compileSdk = 35`，`abiFilters += "arm64-v8a"`），`app/libs/*.aar` 自动加载 `sherpa-onnx`，CMake 自动接入 `app/src/main/cpp/CMakeLists.txt`（可通过 `-PenableNativeLlama=false` 或目录存在检测在无源码时降级跳过，避免单测阶段阻塞）。

- [ ] **Step 1: 创建 Gradle 构建配置与版本目录**
  - 在 `gradle/libs.versions.toml` 锁定 AGP `8.7.3`、Kotlin `2.0.21`、Compose BOM `2024.12.01`、Coroutines `1.9.0`、OkHttp `4.12.0`、JUnit `4.13.2`、`kotlinx-coroutines-test` `1.9.0`、`androidx.core:core-ktx`、`androidx.activity:activity-compose`、`androidx.lifecycle:lifecycle-runtime-ktx`、`androidx.navigation:navigation-compose`。
  - `app/build.gradle.kts` 配置 `ndk.abiFilters = setOf("arm64-v8a")`，启用 `compose = true`，`externalNativeBuild.cmake` 指向 `src/main/cpp/CMakeLists.txt`，`packaging.jniLibs.useLegacyPackaging = false`，并引入 `fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar")))`。
  - `app/proguard-rules.pro` 保留 `com.k2fsa.sherpa.onnx.**` 与 `com.zimujun.app.pipeline.LlamaMtEngine` 的 JNI 方法签名。

- [ ] **Step 2: 配置 `AndroidManifest.xml`、资源与 `.gitignore`**
  - 声明权限：`INTERNET`、`SYSTEM_ALERT_WINDOW`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PROJECTION`、`FOREGROUND_SERVICE_MICROPHONE`、`RECORD_AUDIO`、`POST_NOTIFICATIONS`。
  - 声明 `AudioCaptureService`（`android:foregroundServiceType="mediaProjection|microphone"`、`android:exported="false"`）与 `SubtitleTileService`（`BIND_QUICK_SETTINGS_TILE`、`android:exported="true"`）。
  - `.gitignore` 排除 `local.properties`、`build/`、`.gradle/`、`app/libs/*.aar`、`app/src/main/cpp/third_party/llama.cpp/`、模型文件（`*.onnx`、`*.gguf`）与签名密钥。

- [ ] **Step 3: 编写 `.github/workflows/android-build.yml`**
  - 触发条件：`push` 到 `main`、`pull_request` 及 `workflow_dispatch`。
  - 步骤：检出代码 → 配置 Temurin JDK 17 → 安装 Android SDK（`platforms;android-35`、`build-tools;35.0.0`、`ndk;27.2.12479018`、`cmake;3.22.1`）→ 下载固定 release 版本的 `sherpa-onnx` Android AAR 到 `app/libs/`（使用 GitHub env `SHERPA_ONNX_VERSION`，带缓存）→ 浅克隆固定 tag/commit 的 `ggml-org/llama.cpp` 到 `app/src/main/cpp/third_party/llama.cpp`（带缓存）→ 配置 Gradle Wrapper（如仓库未含 `gradlew` 则通过 `gradle/actions/setup-gradle` + 指定 Gradle `8.10.2` 执行）→ 运行 `gradle testDebugUnitTest assembleDebug` → 检查 `app/build/outputs/apk/debug/app-debug.apk` 体积并上传 Artifact。

- [ ] **Step 4: 初始化本地 Git 仓库并提交**
  - Run: `git init -b main && git add .gitignore settings.gradle.kts build.gradle.kts gradle.properties gradle/libs.versions.toml app/build.gradle.kts app/proguard-rules.pro app/src/main/AndroidManifest.xml app/src/main/res .github/workflows/android-build.yml && git commit -m "chore: scaffold Android project and GitHub Actions build workflow"`
  - Expected: 本地仓库建立，提交成功，无模型/密钥/二进制入库。

---

### Task 2: 核心领域模型、服务状态机与字幕格式化/标签清洗

**Files:**
- Create: `app/src/main/java/com/zimujun/app/model/SubtitleModels.kt`
- Create: `app/src/main/java/com/zimujun/app/pipeline/ServiceStateMachine.kt`
- Create: `app/src/main/java/com/zimujun/app/util/SubtitleFormatter.kt`
- Test: `app/src/test/java/com/zimujun/app/pipeline/ServiceStateMachineTest.kt`
- Test: `app/src/test/java/com/zimujun/app/util/SubtitleFormatterTest.kt`

**Interfaces:**
- Consumes: 无
- Produces:
  - `enum class CaptureSource { PLAYBACK_CAPTURE, MICROPHONE }`
  - `enum class LanguageMode(val sherpaCode: String) { AUTO(""), ENGLISH("en"), JAPANESE("ja") }`
  - `enum class DetectedLanguage { ZH, EN, JA, OTHER, UNKNOWN }`
  - `enum class ServiceState { IDLE, CHECKING_MODELS, REQUESTING_PERMISSION, LOADING_MODELS, RUNNING_CAPTURE, PAUSED, STOPPING }`
  - `sealed interface ServiceEvent`（含 `StartRequested`, `ModelsValid`, `ModelsInvalid(val missing: List<String>)`, `PermissionGranted`, `PermissionDenied`, `ModelsLoaded`, `ModelsLoadFailed(val reason: String)`, `PauseRequested`, `ResumeRequested`, `StopRequested`, `ProjectionStopped`, `CleanupComplete`）
  - `data class SubtitleDisplay(val text: String, val updatedAtMs: Long, val isVisible: Boolean)`
  - `data class ParsedAsrOutput(val language: DetectedLanguage, val cleanText: String, val shouldSkip: Boolean, val shouldTranslate: Boolean)`
  - `class ServiceStateMachine(initial: ServiceState = ServiceState.IDLE)`：`val state: ServiceState`、`fun transition(event: ServiceEvent): ServiceState`
  - `object SubtitleFormatter`：
    - `fun parseAsrOutput(rawText: String, forcedLanguage: LanguageMode = LanguageMode.AUTO): ParsedAsrOutput`
    - `fun cleanTranslationOutput(raw: String): String`
    - `fun formatForOverlay(text: String, maxCharsPerLine: Int = 18, maxLines: Int = 2): String`
    - `fun buildHyMtPrompt(sourceText: String): String`（严格使用官方中文翻译提示词：`将以下文本翻译为中文，注意只需要输出翻译后的结果，不要额外解释：\n{source_text}`）

- [ ] **Step 1: 编写失败单元测试**
  - `ServiceStateMachineTest`：
    - `normalHappyPath()`：`IDLE → CHECKING_MODELS → REQUESTING_PERMISSION → LOADING_MODELS → RUNNING_CAPTURE → PAUSED → RUNNING_CAPTURE → STOPPING → IDLE`
    - `projectionStoppedFromLoadingModelsForcesStopping()`：验证 Review Focus #1（`LOADING_MODELS` 下收到 `ProjectionStopped` → `STOPPING` → `CleanupComplete` → `IDLE`）
    - `projectionStoppedFromPausedForcesStopping()`：验证 Review Focus #1（`PAUSED` 下收到 `ProjectionStopped` → `STOPPING`）
    - `modelsInvalidReturnsIdle()`：`CHECKING_MODELS` + `ModelsInvalid` → `IDLE`
    - `duplicateStopOrInvalidEventIsSafeNoOp()`：处于 `IDLE` 收到 `ProjectionStopped` 保持 `IDLE`
  - `SubtitleFormatterTest`：
    - `parsesMixedTagsAndExtractsJapanese()`：验证 Review Focus #3（输入 `<|ja|><|NEUTRAL|><|BGM|><|withitn|>今日はいい天気ですね。` → `language == JA`, `cleanText == "今日はいい天気ですね。"`, `shouldSkip == false`, `shouldTranslate == true`）
    - `skipsPureNoiseAndEmptyTags()`：输入 `<|en|><|Laughter|>`、`<|BGM|>`、`   ...  ` → `shouldSkip == true`
    - `passesThroughChineseWithoutTranslation()`：输入 `<|zh|><|NEUTRAL|><|Speech|><|withitn|>你好世界。` → `language == ZH`, `shouldTranslate == false`, `shouldSkip == false`
    - `cleansTranslationPrefixAndQuotes()`：输入 `"翻译：你好呀\n欢迎回来"` → `"你好呀 欢迎回来"`
    - `formatsToMaxTwoLinesKeepingLatestClause()`：超长译文按中文标点优先保留最新分句且输出不超过 `2` 行
    - `buildsOfficialHyMtPrompt()`：断言 `buildHyMtPrompt("Hello")` 精确等于 `"将以下文本翻译为中文，注意只需要输出翻译后的结果，不要额外解释：\nHello"`

- [ ] **Step 2: 确认测试在实现前不可编译/失败**
  - 预期：CI 或本地 Gradle 运行 `gradle testDebugUnitTest --tests "*ServiceStateMachineTest" --tests "*SubtitleFormatterTest"` 在未创建源文件时失败。

- [ ] **Step 3: 实现 `SubtitleModels.kt`、`ServiceStateMachine.kt`、`SubtitleFormatter.kt`**
  - `SubtitleFormatter.parseAsrOutput` 使用正则提取并剥离所有 `<|...|>` 标签；识别事件噪音标签集合（`BGM`, `Laughter`, `Applause`, `Cry`, `Sneeze`, `Cough`, `Breath`, `Event_UNK` 等）；若剥离标签与纯标点后为空则 `shouldSkip = true`；若仅含纯非语音标签且无有效字母/汉字/假名则 `shouldSkip = true`。
  - `formatForOverlay` 超过 `maxCharsPerLine * maxLines` 时，优先在 `，。！？；、` 处保留最新末尾语义，兜底保留尾部可见字符并前加 `…`。

- [ ] **Step 4: 验证单测并提交**
  - CI 验证命令：`gradle testDebugUnitTest --tests "*ServiceStateMachineTest" --tests "*SubtitleFormatterTest"` → PASS
  - Commit：`git add app/src/main/java/com/zimujun/app/model app/src/main/java/com/zimujun/app/pipeline/ServiceStateMachine.kt app/src/main/java/com/zimujun/app/util/SubtitleFormatter.kt app/src/test && git commit -m "feat: add core models, state machine and subtitle formatter"`

---

### Task 3: PCM 静音/DRM 检测器与异步背压调度流水线

**Files:**
- Create: `app/src/main/java/com/zimujun/app/pipeline/SilenceDetector.kt`
- Create: `app/src/main/java/com/zimujun/app/pipeline/EnginePorts.kt`
- Create: `app/src/main/java/com/zimujun/app/pipeline/SubtitlePipeline.kt`
- Test: `app/src/test/java/com/zimujun/app/pipeline/SilenceDetectorTest.kt`
- Test: `app/src/test/java/com/zimujun/app/pipeline/SubtitlePipelineTest.kt`

**Interfaces:**
- Consumes: `SubtitleModels.kt`, `SubtitleFormatter.kt`
- Produces:
  - `class SilenceDetector(val drmSilenceThresholdMs: Long = 5_000L, val rmsThreshold: Double = 1e-4)`：
    - `fun onAudioFrame(samples: ShortArray, count: Int, timestampMs: Long): Boolean`（返回是否应展示 DRM 静音提示）
    - `fun reset()`
  - `interface AsrPort { fun processPcm(samples: FloatArray): List<String>; fun setLanguage(mode: LanguageMode); fun release() }`
  - `interface MtPort { fun translateToChinese(sourceText: String): String; fun cancel(); fun release() }`
  - `class SubtitlePipeline(asr: AsrPort, mt: MtPort, scope: CoroutineScope, clockMs: () -> Long, fadeOutMs: Long = 6_000L)`：
    - `val subtitleFlow: StateFlow<SubtitleDisplay>`
    - `val drmSilenceWarning: StateFlow<Boolean>`
    - `fun start(source: CaptureSource)`
    - `fun submitPcm16(samples: ShortArray, count: Int)`
    - `fun switchSource(source: CaptureSource)`（切换至 `MICROPHONE` 时立即重置 `SilenceDetector` 并清除 `drmSilenceWarning`）
    - `fun setLanguageMode(mode: LanguageMode)`
    - `fun pause()` / `fun resume()` / `fun stop()`

- [ ] **Step 1: 编写失败单元测试**
  - `SilenceDetectorTest`：
    - `triggersWarningAfterFiveSecondsOfZeroPcm()`：连续输入 0 样本达 `5000ms` 后返回 `true`，`4999ms` 时为 `false`
    - `clearsWarningImmediatelyOnValidAudio()`：验证 Review Focus #2（触发警告后输入非零音频帧，立刻返回 `false` 并重新累计静音时长）
    - `resetClearsWarningState()`：验证 Review Focus #2（`reset()` 后状态归零）
  - `SubtitlePipelineTest`：
    - `dropsOldestSegmentWhenTranslationQueueOverflows()`：验证 Review Focus #4（使用可控假 `MtPort` 延迟返回，快速送入 4 句外语，断言最终只翻译并显示最新句、未处理旧句被丢弃）
    - `chineseUtteranceBypassesMtPort()`：假 `AsrPort` 输出 `<|zh|>你好`，断言 `mt.callCount == 0` 且 `subtitleFlow` 立即更新为 `"你好"`
    - `noiseUtteranceDoesNotOverwriteCurrentSubtitle()`：先输出有效中文，再送入 `<|BGM|>`，断言当前字幕不被覆盖
    - `autoFadesOutAfterSixSecondsOfSilence()`：用虚拟时钟推进 `6001ms`，断言 `subtitleFlow.value.isVisible == false`
    - `switchingToMicrophoneClearsDrmWarning()`：验证 Review Focus #2（内录触发警告后调用 `switchSource(MICROPHONE)`，断言 `drmSilenceWarning.value == false`）

- [ ] **Step 2: 实现 `SilenceDetector.kt`、`EnginePorts.kt`、`SubtitlePipeline.kt`**
  - `SubtitlePipeline` 使用两个 `Channel(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)`：一个缓冲音频段/识别输入，一个缓冲待翻译外语句；保证永远优先处理最新台词；`stop()` 时关闭协程、调用 `mt.cancel()`、`asr.release()`、`mt.release()`，不落盘任何音频或文本。
  - 仅在 `CaptureSource.PLAYBACK_CAPTURE` 模式下更新 `SilenceDetector`。

- [ ] **Step 3: 验证单测并提交**
  - CI 验证命令：`gradle testDebugUnitTest --tests "*SilenceDetectorTest" --tests "*SubtitlePipelineTest"` → PASS
  - Commit：`git add app/src/main/java/com/zimujun/app/pipeline/SilenceDetector.kt app/src/main/java/com/zimujun/app/pipeline/EnginePorts.kt app/src/main/java/com/zimujun/app/pipeline/SubtitlePipeline.kt app/src/test && git commit -m "feat: add silence detector and backpressure subtitle pipeline"`

---

### Task 4: 离线模型存储、完整性校验、SAF 导入与镜像下载器

**Files:**
- Create: `app/src/main/java/com/zimujun/app/pipeline/ModelSpec.kt`
- Create: `app/src/main/java/com/zimujun/app/pipeline/ModelStore.kt`
- Create: `app/src/main/java/com/zimujun/app/pipeline/ModelDownloader.kt`
- Test: `app/src/test/java/com/zimujun/app/pipeline/ModelStoreTest.kt`

**Interfaces:**
- Consumes: OkHttp 4.x（仅 `ModelDownloader`）
- Produces:
  - `enum class ModelId { SILERO_VAD, SENSE_VOICE_MODEL, SENSE_VOICE_TOKENS, HY_MT_GGUF }`
  - `data class ModelSpec(val id: ModelId, val displayName: String, val fileName: String, val approxBytes: Long, val minValidBytes: Long, val mirrorUrl: String, val sha256: String? = null)`
  - `data class ModelStatus(val spec: ModelSpec, val exists: Boolean, val sizeBytes: Long, val isValid: Boolean, val customPath: String? = null)`
  - `class ModelStore(private val modelsDir: File)`：
    - `fun resolveFile(id: ModelId): File`
    - `fun statusOf(id: ModelId): ModelStatus`
    - `fun allReady(): Boolean`
    - `fun missingOrInvalid(): List<ModelSpec>`
    - `fun importFromStream(id: ModelId, input: InputStream, expectedSha256: String? = null, overrideFileName: String? = null): Result<File>`
    - `fun clearAll(): Boolean`
    - `fun totalBytesUsed(): Long`
  - `class ModelDownloader(private val client: OkHttpClient = OkHttpClient())`：
    - `suspend fun downloadWithResume(url: String, targetFile: File, expectedSha256: String? = null, onProgress: (downloaded: Long, total: Long) -> Unit): Result<File>`

- [ ] **Step 1: 编写失败单元测试**
  - `ModelStoreTest`（使用 JUnit `TemporaryFolder`）：
    - `reportsMissingWhenDirectoryEmpty()`：`allReady() == false` 且 `missingOrInvalid().size == 4`
    - `importsAndValidatesFilesWithSha256()`：写入模拟字节并传正确 SHA256 → `isValid == true`；传错误 SHA256 → 返回失败且不保留损坏目标文件
    - `rejectsTruncatedFileBelowMinValidBytes()`：文件字节数小于 `minValidBytes` 时 `isValid == false`
    - `supportsCustomGgufReplacement()`：导入自定义 `.gguf` 文件后 `resolveFile(HY_MT_GGUF)` 指向新文件且 `clearAll()` 清空目录

- [ ] **Step 2: 实现 `ModelSpec.kt`、`ModelStore.kt`、`ModelDownloader.kt`**
  - 预设 4 个文件项（国内优先 ModelScope 镜像 URL 集中配置在 `ModelSpec.kt` 常量中，便于真机实测替换；同时提供自定义 `.gguf` 导入入口）。
  - `importFromStream` 与 `downloadWithResume` 均先写入 `*.part` 临时文件，校验通过后原子 `renameTo` 覆盖正式文件，杜绝半截损坏文件。
  - `downloadWithResume` 支持 HTTP `Range: bytes=<offset>-` 断点续传并响应协程取消。

- [ ] **Step 3: 验证单测并提交**
  - CI 验证命令：`gradle testDebugUnitTest --tests "*ModelStoreTest"` → PASS
  - Commit：`git add app/src/main/java/com/zimujun/app/pipeline/Model*.kt app/src/test/java/com/zimujun/app/pipeline/ModelStoreTest.kt && git commit -m "feat: add offline model store, verification and resumable downloader"`

---

### Task 5: 横竖屏比例坐标计算器与 `WindowManager` 悬浮字幕层

**Files:**
- Create: `app/src/main/java/com/zimujun/app/overlay/OverlayPositionCalculator.kt`
- Create: `app/src/main/java/com/zimujun/app/overlay/OverlayPrefs.kt`
- Create: `app/src/main/java/com/zimujun/app/overlay/SubtitleOverlay.kt`
- Test: `app/src/test/java/com/zimujun/app/overlay/OverlayPositionCalculatorTest.kt`

**Interfaces:**
- Consumes: `SubtitleModels.kt`
- Produces:
  - `data class RelativePos(val rx: Float, val ry: Float)`（范围 `0f..1f`）
  - `data class ScreenBounds(val widthPx: Int, val heightPx: Int, val insetLeft: Int, val insetTop: Int, val insetRight: Int, val insetBottom: Int)`
  - `data class PixelPos(val x: Int, val y: Int)`
  - `object OverlayPositionCalculator`：
    - `fun toPixelPos(rel: RelativePos, bounds: ScreenBounds, viewW: Int, viewH: Int): PixelPos`
    - `fun toRelativePos(x: Int, y: Int, bounds: ScreenBounds, viewW: Int, viewH: Int): RelativePos`
    - `fun clampAnchorPos(x: Int, y: Int, bounds: ScreenBounds, anchorW: Int, anchorH: Int): PixelPos`
  - `class OverlayPrefs(context: Context)`：持久化字号（默认 `18f` sp）、背景透明度（默认 `0.65f`）、竖屏/横屏两套 `RelativePos`（默认 `(0.5f, 0.80f)`）、识别语言、音频源。
  - `class SubtitleOverlay(context: Context, prefs: OverlayPrefs, callbacks: OverlayCallbacks)`：
    - `show()` / `hide()` / `updateSubtitle(display: SubtitleDisplay)` / `setLocked(locked: Boolean)` / `setLoadingMessage(msg: String?)` / `setDrmWarning(visible: Boolean)` / `applyStyle(fontSp: Float, bgAlpha: Float)` / `onConfigurationChanged()`

- [ ] **Step 1: 编写失败单元测试**
  - `OverlayPositionCalculatorTest`：
    - `mapsRelativePositionAndClampsAcrossPortraitToLandscape()`：验证 Review Focus #5（竖屏 `1264x2800` → 横屏 `2800x1264` 含状态栏/手势条 inset，断言返回的 `PixelPos` 始终满足 `insetLeft <= x <= width - insetRight - viewW` 与 `insetTop <= y <= height - insetBottom - viewH`）
    - `handlesViewLargerThanUsableHeightWithoutNegativeCoords()`：安全退化返回 `(insetLeft, insetTop)`
    - `roundTripPixelToRelativeIsStable()`：往返误差 `<= 1px`
    - `clampsUnlockAnchorInsideInsets()`：验证 Review Focus #5（锚点拖出屏幕外被强制拉回安全区内）

- [ ] **Step 2: 实现 `OverlayPositionCalculator.kt`、`OverlayPrefs.kt`、`SubtitleOverlay.kt`**
  - 使用轻量原生 `WindowManager` 视图（`TYPE_APPLICATION_OVERLAY`）：
    - 字幕窗：纯中文 `TextView`（最多 2 行，150ms 淡入 / 400ms 淡出）；**锁定穿透态**动态设置 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`；可编辑态支持单指拖拽并在松手时按当前屏幕方向保存 `RelativePos`。
    - 悬浮小胶囊：平时收起为半透明小圆点（4 秒无操作降透明至 `0.3f`），展开包含 `[锁穿透 | A- | A+ | 内录/麦 | 自动/英/日 | ×]`；锁定态仅保留贴边 `[🔒]` 解锁锚点。
    - DRM 静音轻提示条：顶部小气泡 + 一键切麦克风按钮。

- [ ] **Step 3: 验证单测并提交**
  - CI 验证命令：`gradle testDebugUnitTest --tests "*OverlayPositionCalculatorTest"` → PASS
  - Commit：`git add app/src/main/java/com/zimujun/app/overlay app/src/test/java/com/zimujun/app/overlay && git commit -m "feat: add orientation-aware overlay calculator and floating subtitle view"`

---

### Task 6: Android 15/16+ `AudioCaptureService`、`CaptureNotifier` 与 `SubtitleTileService`

**Files:**
- Create: `app/src/main/java/com/zimujun/app/service/CaptureNotifier.kt`
- Create: `app/src/main/java/com/zimujun/app/service/AudioCaptureService.kt`
- Create: `app/src/main/java/com/zimujun/app/service/SubtitleTileService.kt`

**Interfaces:**
- Consumes: `ServiceStateMachine`, `SubtitlePipeline`, `ModelStore`, `SubtitleOverlay`, `OverlayPrefs`, `SherpaAsrEngine` (Task 7), `LlamaMtEngine` (Task 8)
- Produces:
  - `object AudioCaptureService` 静态动作常量：`ACTION_START_PLAYBACK`, `ACTION_START_MIC`, `ACTION_SWITCH_MIC`, `ACTION_PAUSE`, `ACTION_RESUME`, `ACTION_UNLOCK`, `ACTION_STOP`
  - 公开只读状态流 `companion object { val state: StateFlow<ServiceState>; val lastMessage: StateFlow<String?> }`（供主页与磁贴订阅）
  - `CaptureNotifier` 提供通知渠道创建及带 `[暂停/恢复 | 解锁 | 停止]` 操作的前台通知；`onStop()` 结束通知提示“录屏授权已因锁屏或手动停止而结束，点此重新开启”。

- [ ] **Step 1: 实现 `CaptureNotifier.kt`**
  - Android 13+ 安全创建低打扰通知渠道（`IMPORTANCE_LOW`），构建 `PendingIntent.FLAG_IMMUTABLE` 按钮动作。

- [ ] **Step 2: 实现 `AudioCaptureService.kt`**
  - 严格遵守 Android 15/16+ 顺序：
    1. 内录模式：`startForeground(id, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` → `getMediaProjection(resultCode, data)` → **立刻调用 `registerCallback(projectionCallback, mainHandler)`**（在 `onStop()` 无条件触发 `ServiceEvent.ProjectionStopped` 清理全部资源）→ 构建 `AudioPlaybackCaptureConfiguration`（`USAGE_MEDIA`、`USAGE_GAME`、`USAGE_UNKNOWN`）→ 创建 `AudioRecord`（`16000Hz`, `CHANNEL_IN_MONO`, `ENCODING_PCM_16BIT`）。
    2. 麦克风模式：`startForeground(id, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)` → 使用 `MediaRecorder.AudioSource.MIC` 创建 `AudioRecord`。
  - 后台协程异步校验模型、初始化 `SherpaAsrEngine` 与 `LlamaMtEngine` 并更新悬浮胶囊加载提示；任一环节失败时干净回退 `IDLE` 并释放内存。
  - 在 `onConfigurationChanged` 中转发至 `SubtitleOverlay.onConfigurationChanged()`。

- [ ] **Step 3: 实现 `SubtitleTileService.kt`**
  - 下拉快捷设置磁贴（P1）：运行中点击发送 `ACTION_STOP`，未运行时拉起 `MainActivity`（携带自动发起授权标记）。

- [ ] **Step 4: 提交**
  - Commit：`git add app/src/main/java/com/zimujun/app/service && git commit -m "feat: add Android 15/16 compliant AudioCaptureService, notifier and QS tile"`

---

### Task 7: `sherpa-onnx` 离线 ASR 引擎封装（Silero VAD + SenseVoice-Small）

**Files:**
- Create: `app/src/main/java/com/zimujun/app/pipeline/SherpaAsrEngine.kt`

**Interfaces:**
- Consumes: `EnginePorts.kt` (`AsrPort`), `ModelStore.kt`, `SubtitleModels.kt` (`LanguageMode`), `sherpa-onnx` AAR (`com.k2fsa.sherpa.onnx.*`)
- Produces: `class SherpaAsrEngine(private val modelStore: ModelStore, private val initialLanguage: LanguageMode = LanguageMode.AUTO, private val numThreads: Int = 2) : AsrPort`

- [ ] **Step 1: 实现 `SherpaAsrEngine.kt`**
  - 从 `modelStore.resolveFile(...)` 读取私有目录路径初始化：
    - `Vad`（`SileroVadModelConfig`：`threshold = 0.5f`, `minSpeechDuration = 0.25f`, `minSilenceDuration = 0.45f`, `windowSize = 512`, `sampleRate = 16000`, `maxSpeechDuration = 9.0f` 防长句堆积）。
    - `OfflineRecognizer`（`OfflineSenseVoiceModelConfig`：`model = model.int8.onnx`, `tokens = tokens.txt`, `language = initialLanguage.sherpaCode`, `useInverseTextNormalization = true`, `numThreads = numThreads`, `provider = "cpu"`）。
  - `processPcm(samples: FloatArray)` 将 PCM 归一化浮点数据喂入 `vad.acceptWaveform(samples)`，循环取出所有就绪语音段 `vad.front.samples` 调用 `OfflineRecognizer` 解码并收集原始文本（保留 `<|zh|>`/`<|en|>`/`<|ja|>` 与事件标签供 `SubtitleFormatter` 解析），务必调用 `stream.release()` 与 `vad.pop()` 防原生内存泄漏。
  - `setLanguage(mode: LanguageMode)` 安全切换语种（重建配置或记录并应用到下一次识别）；`release()` 幂等释放 `recognizer` 与 `vad`。

- [ ] **Step 2: 注意 API 签名核对**
  - 在 GitHub Actions 首次编译时核对拉取的 `sherpa-onnx` AAR 具体 Kotlin 构造参数名（如 `useItn` vs `useInverseTextNormalization`、`sileroVad` vs `sileroVadModelConfig`），若有版本差异仅微调此文件适配。

- [ ] **Step 3: 提交**
  - Commit：`git add app/src/main/java/com/zimujun/app/pipeline/SherpaAsrEngine.kt && git commit -m "feat: implement SherpaAsrEngine with Silero VAD and SenseVoice"`

---

### Task 8: `llama.cpp` Android NDK JNI 层与 `HY-MT1.5-1.8B` 离线翻译引擎

**Files:**
- Create: `app/src/main/cpp/CMakeLists.txt`
- Create: `app/src/main/cpp/llama_jni.cpp`
- Create: `app/src/main/java/com/zimujun/app/pipeline/LlamaMtEngine.kt`

**Interfaces:**
- Consumes: `EnginePorts.kt` (`MtPort`), `ModelStore.kt`, `SubtitleFormatter.kt` (`buildHyMtPrompt`, `cleanTranslationOutput`), `app/src/main/cpp/third_party/llama.cpp`
- Produces:
  - JNI 原生库 `libzimujun_llama.so`（导出 `nativeLoad`, `nativeTranslate`, `nativeCancel`, `nativeRelease`）
  - `class LlamaMtEngine(private val modelStore: ModelStore, private val nThreads: Int = 4, private val nCtx: Int = 512, private val maxTokens: Int = 128) : MtPort`

- [ ] **Step 1: 编写 `app/src/main/cpp/CMakeLists.txt`**
  - 若 `third_party/llama.cpp/CMakeLists.txt` 存在，关闭测试/示例/服务器（`LLAMA_BUILD_TESTS=OFF`、`LLAMA_BUILD_EXAMPLES=OFF`、`LLAMA_BUILD_SERVER=OFF`、`LLAMA_CURL=OFF`），启用 `arm64-v8a` 优化（`-O3 -march=armv8.2-a+dotprod`），编译 `llama_jni.cpp` 链接 `llama`、`ggml`、`log`、`android`。

- [ ] **Step 2: 编写精简 `app/src/main/cpp/llama_jni.cpp`**
  - 使用现代 `llama.cpp` C API：`llama_backend_init()` → `llama_model_load_from_file(path, model_params)`（开启 `use_mmap = true` 降低峰值 RAM）→ `llama_init_from_model(model, ctx_params)`（`n_ctx = 512`, `n_threads = nThreads`）。
  - `nativeTranslate`：清空当前 KV Cache（单句模式避免旧上下文污染）、分词 → `llama_decode` → 低温采样（`temp = 0.1`, `top_p = 0.9`, `repeat_penalty = 1.05`）最多 `maxTokens` 个 token，检测到 EOS 或 `std::atomic<bool> g_cancelled` 立即中止；严格释放 `llama_sampler` 与检查 UTF-8 边界。
  - `nativeCancel` 原子置位中断标志；`nativeRelease` 释放 `ctx`、`model` 与 backend，全部加互斥锁防竞态崩溃。

- [ ] **Step 3: 编写 `LlamaMtEngine.kt`**
  - `init` 中安全加载 `System.loadLibrary("zimujun_llama")`，若模型不存在或加载失败抛出明确异常供服务捕获回退。
  - `translateToChinese(sourceText)` 调用 `SubtitleFormatter.buildHyMtPrompt(sourceText)` → `nativeTranslate` → `SubtitleFormatter.cleanTranslationOutput(...)`。

- [ ] **Step 4: 提交**
  - Commit：`git add app/src/main/cpp app/src/main/java/com/zimujun/app/pipeline/LlamaMtEngine.kt && git commit -m "feat: add llama.cpp Android JNI wrapper and HY-MT1.5-1.8B engine"`

---

### Task 9: Jetpack Compose 主页、模型管理页、真我/ColorOS 权限引导与 `MainActivity`

**Files:**
- Create: `app/src/main/java/com/zimujun/app/ui/HomeScreen.kt`
- Create: `app/src/main/java/com/zimujun/app/ui/ModelsScreen.kt`
- Create: `app/src/main/java/com/zimujun/app/ui/PermissionGuide.kt`
- Create: `app/src/main/java/com/zimujun/app/MainActivity.kt`

**Interfaces:**
- Consumes: `OverlayPrefs`, `ModelStore`, `ModelDownloader`, `AudioCaptureService`, `ServiceState`
- Produces: 可直接运行的极简 3 视图 App（主页控制面板 + 模型管理页 + 悬浮窗/通知/真我保活引导）。

- [ ] **Step 1: 实现 `PermissionGuide.kt`**
  - 封装跳转系统悬浮窗设置（`ACTION_MANAGE_OVERLAY_PERMISSION`）、通知权限请求（Android 13+ `POST_NOTIFICATIONS`）、忽略电池优化（`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`）与真我/ColorOS 应用详情保活提示文案。

- [ ] **Step 2: 实现 `HomeScreen.kt`（严格对齐 `docs/02-prd.md` 第 2.1 节线框图）**
  - 顶部状态卡（模型就绪 / 未就绪可点击进模型页）、权限状态标签行（悬浮窗 / 通知 / 保活引导）、识别语言分段选择（自动 / 英语 / 日语）、声音来源选择（系统内录 / 麦克风拾音）、字体大小（`14..28 sp`）与背景透明度（`0.2..0.95`）滑块 + 实时中文预览条、主操作大按钮（开启 / 停止悬浮字幕；未就绪时提示跳转模型页）。

- [ ] **Step 3: 实现 `ModelsScreen.kt`（严格对齐 `docs/02-prd.md` 第 2.3 节线框图）**
  - 分项展示 `Silero VAD`、`SenseVoice-Small int8`（模型+词表）、`HY-MT1.5-1.8B Q4_K_M` 状态与大小；支持「镜像下载」（带进度条与取消）、「从本地导入」（SAF `ActivityResultContracts.OpenDocument`，翻译模型支持自定义 `.gguf`）以及「一键清理全部模型」。

- [ ] **Step 4: 实现 `MainActivity.kt`**
  - 注册 `MediaProjectionManager.createScreenCaptureIntent()` 与 `RECORD_AUDIO`、`POST_NOTIFICATIONS` 的 `ActivityResultLauncher`；处理磁贴拉起自动授权意图；使用 Material 3 深色/浅色自适应主题并承载 `HomeScreen` / `ModelsScreen` 导航。

- [ ] **Step 5: 提交并准备推送至 GitHub Actions 验证（B 方案闭环）**
  - Commit：`git add app/src/main/java/com/zimujun/app/ui app/src/main/java/com/zimujun/app/MainActivity.kt && git commit -m "feat: implement Compose UI screens, model manager and permission flows"`
  - 推送到用户指定的 GitHub 远程仓库后，查看 Actions 日志确保 `gradle testDebugUnitTest assembleDebug` 全部绿灯且 APK 体积 `≤ 45 MB`；下载 APK 到真我 GT8 Pro 按 `docs/01-requirements.md` 第 6 节逐项实机验收。
