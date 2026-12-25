package com.zimujun.app.util

import com.zimujun.app.model.DetectedLanguage
import com.zimujun.app.model.LanguageMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleFormatterTest {

    @Test
    fun parsesMixedTagsAndExtractsJapanese() {
        val parsed = SubtitleFormatter.parseAsrOutput(
            rawText = "<|ja|><|NEUTRAL|><|BGM|><|withitn|>今日はいい天気ですね。",
            forcedLanguage = LanguageMode.AUTO,
        )
        assertEquals(DetectedLanguage.JA, parsed.language)
        assertEquals("今日はいい天気ですね。", parsed.cleanText)
        assertFalse(parsed.shouldSkip)
        assertTrue(parsed.shouldTranslate)
    }

    @Test
    fun skipsPureNoiseAndEmptyTags() {
        listOf(
            "<|en|><|Laughter|>",
            "<|BGM|>",
            "<|ja|><|Applause|>...",
            "   ...  ",
            "",
        ).forEach { raw ->
            val parsed = SubtitleFormatter.parseAsrOutput(raw)
            assertTrue("期望跳过噪音输入: $raw", parsed.shouldSkip)
            assertFalse("跳过时不应送入翻译: $raw", parsed.shouldTranslate)
        }
    }

    @Test
    fun passesThroughChineseWithoutTranslation() {
        val parsed = SubtitleFormatter.parseAsrOutput(
            rawText = "<|zh|><|NEUTRAL|><|Speech|><|withitn|>你好世界。",
            forcedLanguage = LanguageMode.AUTO,
        )
        assertEquals(DetectedLanguage.ZH, parsed.language)
        assertEquals("你好世界。", parsed.cleanText)
        assertFalse(parsed.shouldSkip)
        assertFalse(parsed.shouldTranslate)
    }

    @Test
    fun respectsLangHintWhenTagsStripped() {
        val parsed = SubtitleFormatter.parseAsrOutput(
            rawText = "Good morning everyone.",
            forcedLanguage = LanguageMode.AUTO,
            langHint = "<|en|>",
        )
        assertEquals(DetectedLanguage.EN, parsed.language)
        assertTrue(parsed.shouldTranslate)
    }

    @Test
    fun cleansTranslationPrefixAndQuotes() {
        assertEquals(
            "你好呀 欢迎回来",
            SubtitleFormatter.cleanTranslationOutput("翻译：你好呀\n欢迎回来"),
        )
        assertEquals(
            "今天天气不错。",
            SubtitleFormatter.cleanTranslationOutput("“今天天气不错。”"),
        )
    }

    @Test
    fun formatsToMaxTwoLinesKeepingLatestClause() {
        val longText = "今天早上我们讨论了很久关于这个项目的进展，不过最后大家决定先休息一会儿再继续。"
        val formatted = SubtitleFormatter.formatForOverlay(longText, maxCharsPerLine = 16, maxLines = 2)
        val lines = formatted.lines()
        assertTrue("行数不应超过 2，实际=${lines.size}: $formatted", lines.size <= 2)
        assertTrue("应保留末尾最新语义: $formatted", formatted.contains("继续"))
    }

    @Test
    fun buildsOfficialHyMtPrompt() {
        val expected = "将以下文本翻译为中文，注意只需要输出翻译后的结果，不要额外解释：\nHello"
        assertEquals(expected, SubtitleFormatter.buildHyMtPrompt("Hello"))
    }
}
