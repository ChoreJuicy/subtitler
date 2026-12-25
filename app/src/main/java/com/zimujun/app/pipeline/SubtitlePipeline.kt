package com.zimujun.app.pipeline

import com.zimujun.app.model.CaptureSource
import com.zimujun.app.model.LanguageMode
import com.zimujun.app.model.SubtitleDisplay
import com.zimujun.app.util.SubtitleFormatter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 端到端实时字幕调度流水线（采集 -> VAD+ASR -> 语种分流/噪音过滤 -> MT -> 纯中文显示）。
 *
 * 背压策略：采用容量受限的 [BufferOverflow.DROP_OLDEST] 通道，
 * 宁可丢弃过旧台词，也绝不让字幕随观看时间越积越慢。
 */
class SubtitlePipeline(
    private val asr: AsrPort,
    private val mt: MtPort,
    private val scope: CoroutineScope,
    private val asrDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val mtDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val fadeOutMs: Long = 6_000L,
    private val silenceDetector: SilenceDetector = SilenceDetector(),
) {
    private val pcmChannel = Channel<FloatArray>(
        capacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val translateChannel = Channel<String>(
        capacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val _subtitleFlow = MutableStateFlow(SubtitleDisplay())
    val subtitleFlow: StateFlow<SubtitleDisplay> = _subtitleFlow.asStateFlow()

    private val _drmSilenceWarning = MutableStateFlow(false)
    val drmSilenceWarning: StateFlow<Boolean> = _drmSilenceWarning.asStateFlow()

    @Volatile
    private var captureSource: CaptureSource = CaptureSource.PLAYBACK_CAPTURE

    @Volatile
    private var languageMode: LanguageMode = LanguageMode.AUTO

    @Volatile
    private var paused: Boolean = false

    @Volatile
    private var running: Boolean = false

    private var asrJob: Job? = null
    private var mtJob: Job? = null
    private var fadeOutJob: Job? = null

    fun start(source: CaptureSource = CaptureSource.PLAYBACK_CAPTURE) {
        if (running) return
        running = true
        paused = false
        captureSource = source
        silenceDetector.reset()
        _drmSilenceWarning.value = false

        asrJob = scope.launch(asrDispatcher) {
            for (chunk in pcmChannel) {
                if (!isActive || !running || paused) continue
                val utterances = runCatching { asr.processPcm(chunk) }.getOrNull().orEmpty()
                for (utterance in utterances) {
                    val parsed = SubtitleFormatter.parseAsrOutput(
                        rawText = utterance.rawText,
                        forcedLanguage = languageMode,
                        langHint = utterance.langHint,
                    )
                    if (parsed.shouldSkip) continue
                    if (parsed.shouldTranslate) {
                        translateChannel.trySend(parsed.cleanText)
                    } else {
                        publishSubtitle(parsed.cleanText)
                    }
                }
            }
        }

        mtJob = scope.launch(mtDispatcher) {
            for (sourceText in translateChannel) {
                if (!isActive || !running || paused) continue
                val translated = runCatching { mt.translateToChinese(sourceText) }.getOrNull().orEmpty()
                val cleaned = SubtitleFormatter.cleanTranslationOutput(translated)
                if (cleaned.isNotEmpty() && !paused && running) {
                    publishSubtitle(cleaned)
                }
            }
        }
    }

    /**
     * 提交 16kHz 16-bit 单声道 PCM 帧。仅在内存中转换并入队，零落盘。
     */
    fun submitPcm16(samples: ShortArray, count: Int) {
        if (!running || paused || count <= 0) return
        val safeCount = count.coerceAtMost(samples.size)

        if (captureSource == CaptureSource.PLAYBACK_CAPTURE) {
            val warning = silenceDetector.onAudioFrame(samples, safeCount, clockMs())
            if (_drmSilenceWarning.value != warning) {
                _drmSilenceWarning.value = warning
            }
        }

        val floatChunk = FloatArray(safeCount)
        val scale = 1.0f / 32768.0f
        for (i in 0 until safeCount) {
            floatChunk[i] = samples[i] * scale
        }
        pcmChannel.trySend(floatChunk)
    }

    fun switchSource(source: CaptureSource) {
        captureSource = source
        silenceDetector.reset()
        _drmSilenceWarning.value = false
    }

    fun setLanguageMode(mode: LanguageMode) {
        languageMode = mode
        asr.setLanguage(mode)
    }

    fun pause() {
        paused = true
        mt.cancel()
        silenceDetector.reset()
        _drmSilenceWarning.value = false
    }

    fun resume() {
        paused = false
        silenceDetector.reset()
    }

    fun stop() {
        if (!running && asrJob == null && mtJob == null) return
        running = false
        paused = true
        fadeOutJob?.cancel()
        fadeOutJob = null
        asrJob?.cancel()
        asrJob = null
        mtJob?.cancel()
        mtJob = null
        pcmChannel.close()
        translateChannel.close()
        mt.cancel()
        runCatching { asr.release() }
        runCatching { mt.release() }
        _drmSilenceWarning.value = false
        _subtitleFlow.value = SubtitleDisplay(text = "", updatedAtMs = clockMs(), isVisible = false)
    }

    private fun publishSubtitle(rawChinese: String) {
        val formatted = SubtitleFormatter.formatForOverlay(rawChinese)
        if (formatted.isEmpty()) return
        val now = clockMs()
        _subtitleFlow.value = SubtitleDisplay(
            text = formatted,
            updatedAtMs = now,
            isVisible = true,
        )
        scheduleFadeOut(now)
    }

    private fun scheduleFadeOut(versionTimestamp: Long) {
        fadeOutJob?.cancel()
        fadeOutJob = scope.launch {
            delay(fadeOutMs)
            val current = _subtitleFlow.value
            if (current.isVisible && current.updatedAtMs == versionTimestamp) {
                _subtitleFlow.value = current.copy(isVisible = false)
            }
        }
    }
}
