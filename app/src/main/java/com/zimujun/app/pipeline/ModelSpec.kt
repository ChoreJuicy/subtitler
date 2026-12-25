package com.zimujun.app.pipeline

/**
 * 字幕君纯离线模型标识。
 */
enum class ModelId {
    SILERO_VAD,
    SENSE_VOICE_MODEL,
    SENSE_VOICE_TOKENS,
    HY_MT_GGUF,
}

/**
 * 单个模型文件的规格与国内镜像地址。
 *
 * 注：所有模型权重绝不打包进 APK，仅存放于应用私有目录 `context.filesDir/models/`。
 * 若上游仓库路径调整，仅需更新本文件中的 [mirrorUrl] 常量；同时始终保留本地 SAF 导入作为零网络兜底。
 */
data class ModelSpec(
    val id: ModelId,
    val displayName: String,
    val fileName: String,
    val approxBytes: Long,
    val minValidBytes: Long,
    val mirrorUrl: String,
    val sha256: String? = null,
    val allowCustomFileName: Boolean = false,
)

object ModelCatalog {
    val ALL: List<ModelSpec> = listOf(
        ModelSpec(
            id = ModelId.SILERO_VAD,
            displayName = "语音检测 (Silero VAD)",
            fileName = "silero_vad.onnx",
            approxBytes = 2L * 1024L * 1024L,
            minValidBytes = 100L * 1024L,
            mirrorUrl = "https://hf-mirror.com/csukuangfj/sherpa-onnx-vad-models/resolve/main/silero_vad.onnx",
        ),
        ModelSpec(
            id = ModelId.SENSE_VOICE_MODEL,
            displayName = "语音识别模型 (SenseVoice-Small int8)",
            fileName = "model.int8.onnx",
            approxBytes = 228L * 1024L * 1024L,
            minValidBytes = 50L * 1024L * 1024L,
            mirrorUrl = "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx",
        ),
        ModelSpec(
            id = ModelId.SENSE_VOICE_TOKENS,
            displayName = "语音识别词表 (tokens.txt)",
            fileName = "tokens.txt",
            approxBytes = 320L * 1024L,
            minValidBytes = 10L * 1024L,
            mirrorUrl = "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/tokens.txt",
        ),
        ModelSpec(
            id = ModelId.HY_MT_GGUF,
            displayName = "离线翻译 (HY-MT1.5-1.8B Q4_K_M)",
            fileName = "HY-MT1.5-1.8B-Q4_K_M.gguf",
            approxBytes = 1_150L * 1024L * 1024L,
            minValidBytes = 200L * 1024L * 1024L,
            mirrorUrl = "https://hf-mirror.com/tencent/HY-MT1.5-1.8B-GGUF/resolve/main/HY-MT1.5-1.8B-Q4_K_M.gguf",
            allowCustomFileName = true,
        ),
    )

    fun byId(id: ModelId): ModelSpec = ALL.first { it.id == id }
}

/**
 * 模型文件当前在本地的校验状态。
 */
data class ModelStatus(
    val spec: ModelSpec,
    val exists: Boolean,
    val sizeBytes: Long,
    val isValid: Boolean,
    val customPath: String? = null,
)
