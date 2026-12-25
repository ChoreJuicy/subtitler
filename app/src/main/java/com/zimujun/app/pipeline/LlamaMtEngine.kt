package com.zimujun.app.pipeline

import com.zimujun.app.util.SubtitleFormatter

/**
 * 基于 llama.cpp JNI 的 HY-MT1.5-1.8B（GGUF Q4_K_M）离线翻译引擎封装。
 * 通用支持用户导入的任何兼容提示词模板的 `.gguf` 模型文件。
 */
class LlamaMtEngine(
    modelStore: ModelStore,
    nThreads: Int = 4,
    nCtx: Int = 512,
    private val maxTokens: Int = 128,
) : MtPort {

    @Volatile
    private var released: Boolean = false

    init {
        System.loadLibrary("zimujun_llama")
        val modelFile = modelStore.resolveFile(ModelId.HY_MT_GGUF)
        require(modelFile.exists()) { "翻译模型不存在：${modelFile.absolutePath}" }
        val loaded = nativeLoad(modelFile.absolutePath, nThreads, nCtx)
        check(loaded) { "无法加载翻译模型：${modelFile.name}（文件可能损坏或不兼容）" }
    }

    override fun translateToChinese(sourceText: String): String {
        if (released || sourceText.isBlank()) return ""
        val prompt = SubtitleFormatter.buildHyMtPrompt(sourceText)
        val raw = nativeTranslate(prompt, maxTokens)
        return SubtitleFormatter.cleanTranslationOutput(raw)
    }

    override fun cancel() {
        nativeCancel()
    }

    override fun release() {
        if (released) return
        released = true
        nativeCancel()
        nativeRelease()
    }

    private external fun nativeLoad(modelPath: String, nThreads: Int, nCtx: Int): Boolean
    private external fun nativeTranslate(prompt: String, maxTokens: Int): String
    private external fun nativeCancel()
    private external fun nativeRelease()
}
