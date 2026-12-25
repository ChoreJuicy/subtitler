package com.zimujun.app.model

/**
 * 音频采集来源。
 * - [PLAYBACK_CAPTURE]：系统内录（Android 10+ AudioPlaybackCapture，默认）
 * - [MICROPHONE]：麦克风外放拾音兜底（用于 DRM 禁内录 App）
 */
enum class CaptureSource {
    PLAYBACK_CAPTURE,
    MICROPHONE,
}

/**
 * 用户指定的识别语种模式。
 */
enum class LanguageMode(val sherpaCode: String, val label: String) {
    AUTO("", "自动"),
    ENGLISH("en", "英语"),
    JAPANESE("ja", "日语"),
}

/**
 * ASR 识别结果中解析出的语种。
 */
enum class DetectedLanguage {
    ZH,
    EN,
    JA,
    OTHER,
    UNKNOWN,
}

/**
 * 前台字幕服务生命周期状态机。
 */
enum class ServiceState {
    IDLE,
    CHECKING_MODELS,
    REQUESTING_PERMISSION,
    LOADING_MODELS,
    RUNNING_CAPTURE,
    PAUSED,
    STOPPING,
}

/**
 * 驱动 [com.zimujun.app.pipeline.ServiceStateMachine] 的事件。
 */
sealed interface ServiceEvent {
    data object StartRequested : ServiceEvent
    data object ModelsValid : ServiceEvent
    data class ModelsInvalid(val missing: List<String>) : ServiceEvent
    data object PermissionGranted : ServiceEvent
    data object PermissionDenied : ServiceEvent
    data object ModelsLoaded : ServiceEvent
    data class ModelsLoadFailed(val reason: String) : ServiceEvent
    data object PauseRequested : ServiceEvent
    data object ResumeRequested : ServiceEvent
    data object StopRequested : ServiceEvent
    /** 锁屏、状态栏停止投射或系统回收 MediaProjection 时触发 */
    data object ProjectionStopped : ServiceEvent
    data object CleanupComplete : ServiceEvent
}

/**
 * 悬浮窗渲染的纯中文字幕状态。
 */
data class SubtitleDisplay(
    val text: String = "",
    val updatedAtMs: Long = 0L,
    val isVisible: Boolean = false,
)

/**
 * ASR 原始输出经标签提取与噪音过滤后的结构化结果。
 */
data class ParsedAsrOutput(
    val language: DetectedLanguage,
    val cleanText: String,
    val shouldSkip: Boolean,
    val shouldTranslate: Boolean,
)

/**
 * 单个 ASR 断句结果。保留 [langHint] 以便直接使用 sherpa-onnx 的 lang 字段。
 */
data class AsrUtterance(
    val rawText: String,
    val langHint: String = "",
)
