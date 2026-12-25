package com.zimujun.app.pipeline

import com.zimujun.app.model.AsrUtterance
import com.zimujun.app.model.LanguageMode

/**
 * 语音识别引擎抽象端口（便于纯 JVM 单元测试注入假实现）。
 */
interface AsrPort {
    /** 输入 16kHz 归一化浮点 PCM，返回本轮 VAD 切出并解码完成的句子列表。 */
    fun processPcm(samples: FloatArray): List<AsrUtterance>
    fun setLanguage(mode: LanguageMode)
    fun release()
}

/**
 * 离线翻译引擎抽象端口。
 */
interface MtPort {
    fun translateToChinese(sourceText: String): String
    fun cancel()
    fun release()
}
