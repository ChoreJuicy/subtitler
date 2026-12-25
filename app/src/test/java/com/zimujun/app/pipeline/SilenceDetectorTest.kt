package com.zimujun.app.pipeline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceDetectorTest {

    @Test
    fun triggersWarningAfterFiveSecondsOfZeroPcm() {
        val detector = SilenceDetector(drmSilenceThresholdMs = 5_000L)
        val zeros = ShortArray(1600)

        assertFalse(detector.onAudioFrame(zeros, zeros.size, timestampMs = 0L))
        assertFalse(detector.onAudioFrame(zeros, zeros.size, timestampMs = 4_999L))
        assertTrue(detector.onAudioFrame(zeros, zeros.size, timestampMs = 5_000L))
    }

    @Test
    fun clearsWarningImmediatelyOnValidAudio() {
        val detector = SilenceDetector(drmSilenceThresholdMs = 5_000L)
        val zeros = ShortArray(1600)
        val voice = ShortArray(1600) { 8000 }

        detector.onAudioFrame(zeros, zeros.size, timestampMs = 0L)
        assertTrue(detector.onAudioFrame(zeros, zeros.size, timestampMs = 5_100L))
        // 出现有效声音后立即清除提示并重新计时
        assertFalse(detector.onAudioFrame(voice, voice.size, timestampMs = 5_200L))
        assertFalse(detector.onAudioFrame(zeros, zeros.size, timestampMs = 9_000L))
        assertTrue(detector.onAudioFrame(zeros, zeros.size, timestampMs = 14_100L))
    }

    @Test
    fun resetClearsWarningState() {
        val detector = SilenceDetector(drmSilenceThresholdMs = 5_000L)
        val zeros = ShortArray(1600)

        detector.onAudioFrame(zeros, zeros.size, timestampMs = 0L)
        assertTrue(detector.onAudioFrame(zeros, zeros.size, timestampMs = 5_500L))

        detector.reset()
        assertFalse(detector.onAudioFrame(zeros, zeros.size, timestampMs = 6_000L))
    }
}
