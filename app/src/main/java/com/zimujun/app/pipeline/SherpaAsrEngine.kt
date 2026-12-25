package com.zimujun.app.pipeline

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.zimujun.app.model.AsrUtterance
import com.zimujun.app.model.LanguageMode

/**
 * 基于 k2-fsa/sherpa-onnx 预编译 AAR 的纯离线语音引擎：
 * Silero VAD 静音切分 + SenseVoice-Small (int8) 自动语种识别与标点恢复（ITN）。
 */
class SherpaAsrEngine(
    private val modelStore: ModelStore,
    initialLanguage: LanguageMode = LanguageMode.AUTO,
    private val numThreads: Int = 2,
) : AsrPort {
    private val lock = Any()

    @Volatile
    private var currentLanguage: LanguageMode = initialLanguage

    @Volatile
    private var released: Boolean = false

    private var vad: Vad? = null
    private var recognizer: OfflineRecognizer? = null

    init {
        initVad()
        initRecognizer(initialLanguage)
    }

    private fun initVad() {
        val vadPath = modelStore.resolveFile(ModelId.SILERO_VAD).absolutePath
        val sileroConfig = SileroVadModelConfig(
            model = vadPath,
            threshold = 0.5f,
            minSilenceDuration = 0.45f,
            minSpeechDuration = 0.25f,
            windowSize = 512,
            maxSpeechDuration = 9.0f,
        )
        val vadConfig = VadModelConfig(
            sileroVadModelConfig = sileroConfig,
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
            debug = false,
        )
        vad = Vad(assetManager = null, config = vadConfig)
    }

    private fun initRecognizer(language: LanguageMode) {
        val senseVoiceModel = modelStore.resolveFile(ModelId.SENSE_VOICE_MODEL).absolutePath
        val tokensPath = modelStore.resolveFile(ModelId.SENSE_VOICE_TOKENS).absolutePath
        val senseVoice = OfflineSenseVoiceModelConfig(
            model = senseVoiceModel,
            language = language.sherpaCode,
            useInverseTextNormalization = true,
        )
        val modelConfig = OfflineModelConfig(
            senseVoice = senseVoice,
            tokens = tokensPath,
            numThreads = numThreads,
            debug = false,
            provider = "cpu",
        )
        val recognizerConfig = OfflineRecognizerConfig(modelConfig = modelConfig)
        recognizer = OfflineRecognizer(assetManager = null, config = recognizerConfig)
    }

    override fun processPcm(samples: FloatArray): List<AsrUtterance> {
        synchronized(lock) {
            if (released) return emptyList()
            val v = vad ?: return emptyList()
            val rec = recognizer ?: return emptyList()

            v.acceptWaveform(samples)
            val results = mutableListOf<AsrUtterance>()
            while (!v.empty()) {
                val segment = v.front()
                v.pop()
                val stream = rec.createStream()
                try {
                    stream.acceptWaveform(segment.samples, SAMPLE_RATE)
                    rec.decode(stream)
                    val res = rec.getResult(stream)
                    if (res.text.isNotBlank()) {
                        results.add(AsrUtterance(rawText = res.text, langHint = res.lang))
                    }
                } finally {
                    stream.release()
                }
            }
            return results
        }
    }

    override fun setLanguage(mode: LanguageMode) {
        synchronized(lock) {
            if (released || currentLanguage == mode) return
            currentLanguage = mode
            val old = recognizer
            recognizer = null
            runCatching { old?.release() }
            initRecognizer(mode)
        }
    }

    override fun release() {
        synchronized(lock) {
            if (released) return
            released = true
            runCatching { recognizer?.release() }
            runCatching { vad?.release() }
            recognizer = null
            vad = null
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
    }
}
