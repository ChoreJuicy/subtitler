package com.zimujun.app.pipeline

import kotlin.math.sqrt

/**
 * 系统内录静音/DRM 保护检测器。
 * 连续 [drmSilenceThresholdMs]（默认 5 秒）检测到 RMS <= [rmsThreshold] 时返回 true，
 * 提示用户目标 App 可能屏蔽了 AudioPlaybackCapture，可一键切换麦克风拾音兜底。
 */
class SilenceDetector(
    val drmSilenceThresholdMs: Long = 5_000L,
    val rmsThreshold: Double = 1e-4,
) {
    private var silenceStartMs: Long? = null
    private var warningActive: Boolean = false

    @Synchronized
    fun onAudioFrame(samples: ShortArray, count: Int, timestampMs: Long): Boolean {
        val safeCount = count.coerceIn(0, samples.size)
        val rms = computeNormalizedRms(samples, safeCount)
        if (rms > rmsThreshold) {
            silenceStartMs = null
            warningActive = false
            return false
        }

        val start = silenceStartMs
        if (start == null) {
            silenceStartMs = timestampMs
            return warningActive
        }

        if (timestampMs - start >= drmSilenceThresholdMs) {
            warningActive = true
        }
        return warningActive
    }

    @Synchronized
    fun reset() {
        silenceStartMs = null
        warningActive = false
    }

    companion object {
        fun computeNormalizedRms(samples: ShortArray, count: Int): Double {
            if (count <= 0) return 0.0
            var sumSq = 0.0
            for (i in 0 until count) {
                val normalized = samples[i].toDouble() / Short.MAX_VALUE.toDouble()
                sumSq += normalized * normalized
            }
            return sqrt(sumSq / count)
        }
    }
}
