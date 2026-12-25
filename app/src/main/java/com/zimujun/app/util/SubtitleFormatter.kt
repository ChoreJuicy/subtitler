package com.zimujun.app.util

import com.zimujun.app.model.DetectedLanguage
import com.zimujun.app.model.LanguageMode
import com.zimujun.app.model.ParsedAsrOutput

/**
 * 字幕文本清洗、SenseVoice 标签解析、HY-MT1.5 官方 Prompt 拼装与悬浮窗 2 行格式化工具。
 */
object SubtitleFormatter {
    private val TAG_REGEX = Regex("""<\|([^|]+)\|>""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val PUNCT_ONLY_REGEX = Regex("""^[\p{P}\p{S}\s]+$""")
    private val TRANSLATION_PREFIX_REGEX = Regex("""^(?:翻译结果|翻译|译文|中文|结果)\s*[:：]\s*""")
    private val CLAUSE_BREAK_CHARS = charArrayOf('。', '！', '？', '!', '?', '；', ';', '，', ',', '、')

    private val NOISE_EVENT_TAGS = setOf(
        "BGM",
        "LAUGHTER",
        "APPLAUSE",
        "CRY",
        "SNEEZE",
        "COUGH",
        "BREATH",
        "EVENT_UNK",
        "NOISE",
        "SILENCE",
    )

    private val CHINESE_CHAR_REGEX = Regex("""[\u4E00-\u9FFF]""")
    private val JAPANESE_KANA_REGEX = Regex("""[\u3040-\u30FF]""")

    /**
     * 解析 SenseVoice 原始文本（可能携带多层 `<|ja|><|NEUTRAL|><|BGM|><|withitn|>` 标签）。
     */
    fun parseAsrOutput(
        rawText: String,
        forcedLanguage: LanguageMode = LanguageMode.AUTO,
        langHint: String = "",
    ): ParsedAsrOutput {
        val tags = TAG_REGEX.findAll(rawText).map { it.groupValues[1].trim() }.toList()
        val language = resolveLanguage(tags, forcedLanguage, langHint)
        val cleanText = TAG_REGEX.replace(rawText, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

        val hasOnlyNoiseTags = tags.isNotEmpty() && tags.any { it.uppercase() in NOISE_EVENT_TAGS } &&
            tags.none { it.equals("Speech", ignoreCase = true) }

        val shouldSkip = cleanText.isEmpty() ||
            PUNCT_ONLY_REGEX.matches(cleanText) ||
            (hasOnlyNoiseTags && cleanText.length <= 2)

        if (shouldSkip) {
            return ParsedAsrOutput(
                language = language,
                cleanText = "",
                shouldSkip = true,
                shouldTranslate = false,
            )
        }

        // 兜底：当 tags/langHint 未给出语种时，根据假名/纯汉字做轻量启发式判断
        val finalLanguage = if (language == DetectedLanguage.UNKNOWN) {
            when {
                JAPANESE_KANA_REGEX.containsMatchIn(cleanText) -> DetectedLanguage.JA
                CHINESE_CHAR_REGEX.containsMatchIn(cleanText) -> DetectedLanguage.ZH
                else -> DetectedLanguage.UNKNOWN
            }
        } else {
            language
        }

        val shouldTranslate = finalLanguage != DetectedLanguage.ZH
        return ParsedAsrOutput(
            language = finalLanguage,
            cleanText = cleanText,
            shouldSkip = false,
            shouldTranslate = shouldTranslate,
        )
    }

    /**
     * 拼装已核实的 tencent/HY-MT1.5-1.8B 官方中文翻译 Prompt 模板。
     */
    fun buildHyMtPrompt(sourceText: String): String {
        val trimmed = sourceText.trim()
        return "将以下文本翻译为中文，注意只需要输出翻译后的结果，不要额外解释：\n$trimmed"
    }

    /**
     * 清洗翻译模型偶发的前缀、换行与包裹引号，确保仅展示干净纯中文台词。
     */
    fun cleanTranslationOutput(raw: String): String {
        var text = raw
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace(WHITESPACE_REGEX, " ")
            .trim()

        if (text.isEmpty()) return ""

        text = TRANSLATION_PREFIX_REGEX.replaceFirst(text, "").trim()

        // 仅在首尾成对出现包裹引号时剥离，保留句内正常引述
        val quotePairs = listOf('"' to '"', '“' to '”', '「' to '」', '『' to '』')
        for ((open, close) in quotePairs) {
            if (text.length >= 2 && text.first() == open && text.last() == close) {
                text = text.substring(1, text.length - 1).trim()
                break
            }
        }

        return text
    }

    /**
     * 将纯中文字幕格式化为最多 [maxLines] 行，每行约 [maxCharsPerLine] 字。
     * 超长时优先在中文标点处截取最新语义分句，避免截断正在说的内容。
     */
    fun formatForOverlay(
        text: String,
        maxCharsPerLine: Int = 18,
        maxLines: Int = 2,
    ): String {
        val normalized = text.replace(WHITESPACE_REGEX, " ").trim()
        if (normalized.isEmpty()) return ""

        val safeLineChars = maxCharsPerLine.coerceAtLeast(6)
        val safeMaxLines = maxLines.coerceAtLeast(1)
        val maxTotalChars = safeLineChars * safeMaxLines

        val truncated = if (normalized.length <= maxTotalChars) {
            normalized
        } else {
            trimKeepingLatestClause(normalized, maxTotalChars)
        }

        if (safeMaxLines == 1 || truncated.length <= safeLineChars) {
            return truncated
        }

        // 在接近中点位置寻找自然标点或空格断行；若无标点则居中均衡断行，避免末尾孤字
        val idealSplit = truncated.length / 2
        val minSplit = (idealSplit - 6).coerceAtLeast(4)
        val maxSplit = (idealSplit + 6).coerceAtMost(truncated.length - 4).coerceAtLeast(minSplit)
        val breakIndex = (minSplit..maxSplit)
            .filter { truncated[it] in CLAUSE_BREAK_CHARS || truncated[it] == ' ' }
            .minByOrNull { kotlin.math.abs(it - idealSplit) }
            ?.let { if (truncated[it] == ' ') it else it + 1 }
            ?: idealSplit.coerceAtMost(safeLineChars).coerceAtLeast(1)

        val line1 = truncated.substring(0, breakIndex).trim()
        val line2 = truncated.substring(breakIndex).trim()
        return if (line2.isEmpty()) line1 else "$line1\n$line2"
    }

    private fun trimKeepingLatestClause(text: String, maxTotalChars: Int): String {
        val keepWindowStart = (text.length - maxTotalChars).coerceAtLeast(0)
        // 从保留窗口内寻找最早的句读分隔符，优先完整保留末尾分句
        val clauseStart = (keepWindowStart until text.length - 4)
            .firstOrNull { text[it] in CLAUSE_BREAK_CHARS }
            ?.plus(1)
        if (clauseStart != null && clauseStart < text.length - 2) {
            val candidate = text.substring(clauseStart).trim()
            if (candidate.length in 4..maxTotalChars) {
                return candidate
            }
        }
        val tailLen = (maxTotalChars - 1).coerceAtLeast(1)
        return "…" + text.takeLast(tailLen).trimStart()
    }

    private fun resolveLanguage(
        tags: List<String>,
        forcedLanguage: LanguageMode,
        langHint: String,
    ): DetectedLanguage {
        if (forcedLanguage == LanguageMode.ENGLISH) return DetectedLanguage.EN
        if (forcedLanguage == LanguageMode.JAPANESE) return DetectedLanguage.JA

        val candidates = buildList {
            addAll(tags)
            if (langHint.isNotBlank()) add(langHint)
        }
        for (raw in candidates) {
            val normalized = raw.replace("<|", "").replace("|>", "").trim().lowercase()
            when (normalized) {
                "zh", "yue" -> return DetectedLanguage.ZH
                "en" -> return DetectedLanguage.EN
                "ja" -> return DetectedLanguage.JA
                "ko" -> return DetectedLanguage.OTHER
            }
        }
        return DetectedLanguage.UNKNOWN
    }
}
