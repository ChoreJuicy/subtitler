package com.zimujun.app.pipeline

import com.zimujun.app.model.AsrUtterance
import com.zimujun.app.model.CaptureSource
import com.zimujun.app.model.LanguageMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class SubtitlePipelineTest {

    private class FakeAsr(
        private val outputs: List<AsrUtterance> = emptyList(),
        private val dynamicOutput: ((FloatArray) -> List<AsrUtterance>)? = null,
    ) : AsrPort {
        override fun processPcm(samples: FloatArray): List<AsrUtterance> {
            return dynamicOutput?.invoke(samples) ?: outputs
        }

        override fun setLanguage(mode: LanguageMode) = Unit
        override fun release() = Unit
    }

    private class FakeMt(
        private val blockGate: (() -> Unit)? = null,
    ) : MtPort {
        val received = CopyOnWriteArrayList<String>()
        var callCount: Int = 0

        override fun translateToChinese(sourceText: String): String {
            callCount++
            received.add(sourceText)
            blockGate?.invoke()
            return "译:$sourceText"
        }

        override fun cancel() = Unit
        override fun release() = Unit
    }

    @Test
    fun chineseUtteranceBypassesMtPort() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeMt = FakeMt()
        val pipeline = SubtitlePipeline(
            asr = FakeAsr(listOf(AsrUtterance("<|zh|><|NEUTRAL|>你好世界"))),
            mt = fakeMt,
            scope = backgroundScope,
            asrDispatcher = dispatcher,
            mtDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
        )

        pipeline.start(CaptureSource.PLAYBACK_CAPTURE)
        pipeline.submitPcm16(ShortArray(160) { 1000 }, 160)
        runCurrent()

        assertEquals(0, fakeMt.callCount)
        assertTrue(pipeline.subtitleFlow.value.isVisible)
        assertEquals("你好世界", pipeline.subtitleFlow.value.text)
        pipeline.stop()
    }

    @Test
    fun noiseUtteranceDoesNotOverwriteCurrentSubtitle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var step = 0
        val fakeAsr = FakeAsr(dynamicOutput = {
            step++
            if (step == 1) listOf(AsrUtterance("<|zh|>第一句台词"))
            else listOf(AsrUtterance("<|BGM|>"))
        })
        val pipeline = SubtitlePipeline(
            asr = fakeAsr,
            mt = FakeMt(),
            scope = backgroundScope,
            asrDispatcher = dispatcher,
            mtDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
        )

        pipeline.start()
        pipeline.submitPcm16(ShortArray(160) { 1000 }, 160)
        runCurrent()
        assertEquals("第一句台词", pipeline.subtitleFlow.value.text)

        pipeline.submitPcm16(ShortArray(160) { 1000 }, 160)
        runCurrent()
        assertEquals("第一句台词", pipeline.subtitleFlow.value.text)
        assertTrue(pipeline.subtitleFlow.value.isVisible)
        pipeline.stop()
    }

    private class ManualDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.addLast(block)
        }

        fun runAllPending() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }
    }

    @Test
    fun dropsOldestSegmentWhenTranslationQueueOverflows() = runTest {
        val asrDispatcher = StandardTestDispatcher(testScheduler)
        val mtDispatcher = ManualDispatcher()
        var emitIndex = 0
        val fakeAsr = FakeAsr(dynamicOutput = {
            emitIndex++
            listOf(AsrUtterance("<|en|>sentence $emitIndex"))
        })
        val fakeMt = FakeMt()
        val pipeline = SubtitlePipeline(
            asr = fakeAsr,
            mt = fakeMt,
            scope = backgroundScope,
            asrDispatcher = asrDispatcher,
            mtDispatcher = mtDispatcher,
            clockMs = { testScheduler.currentTime },
        )

        pipeline.start()
        // 先让 ASR 连续产出 4 句，同时翻译线程尚未消费，验证容量 1 + DROP_OLDEST
        repeat(4) {
            pipeline.submitPcm16(ShortArray(160) { 1000 }, 160)
            runCurrent()
        }
        // 现在才放行翻译线程消费队列
        mtDispatcher.runAllPending()
        runCurrent()

        assertEquals(1, fakeMt.callCount)
        assertEquals(listOf("sentence 4"), fakeMt.received.toList())
        assertTrue("应保留并渲染最新句", pipeline.subtitleFlow.value.text.contains("sentence 4"))
        pipeline.stop()
    }

    @Test
    fun autoFadesOutAfterSixSecondsOfSilence() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = SubtitlePipeline(
            asr = FakeAsr(listOf(AsrUtterance("<|zh|>稍后淡出"))),
            mt = FakeMt(),
            scope = backgroundScope,
            asrDispatcher = dispatcher,
            mtDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
            fadeOutMs = 6_000L,
        )

        pipeline.start()
        pipeline.submitPcm16(ShortArray(160) { 1000 }, 160)
        runCurrent()
        assertTrue(pipeline.subtitleFlow.value.isVisible)

        advanceTimeBy(5_999L)
        runCurrent()
        assertTrue(pipeline.subtitleFlow.value.isVisible)

        advanceTimeBy(2L)
        runCurrent()
        assertFalse(pipeline.subtitleFlow.value.isVisible)
        pipeline.stop()
    }

    @Test
    fun switchingToMicrophoneClearsDrmWarning() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = SubtitlePipeline(
            asr = FakeAsr(),
            mt = FakeMt(),
            scope = backgroundScope,
            asrDispatcher = dispatcher,
            mtDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
        )

        pipeline.start(CaptureSource.PLAYBACK_CAPTURE)
        pipeline.submitPcm16(ShortArray(160), 160)
        advanceTimeBy(5_100L)
        pipeline.submitPcm16(ShortArray(160), 160)
        assertTrue(pipeline.drmSilenceWarning.value)

        pipeline.switchSource(CaptureSource.MICROPHONE)
        assertFalse(pipeline.drmSilenceWarning.value)
        pipeline.stop()
    }
}
