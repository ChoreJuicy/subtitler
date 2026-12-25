package com.zimujun.app.overlay

import android.content.Context
import com.zimujun.app.model.CaptureSource
import com.zimujun.app.model.LanguageMode

/**
 * 字幕样式、语种/音源偏好与横竖屏两套相对位置持久化存储。
 */
class OverlayPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var fontSizeSp: Float
        get() = sp.getFloat(KEY_FONT_SP, 18f).coerceIn(14f, 28f)
        set(value) = sp.edit().putFloat(KEY_FONT_SP, value.coerceIn(14f, 28f)).apply()

    var backgroundAlpha: Float
        get() = sp.getFloat(KEY_BG_ALPHA, 0.65f).coerceIn(0.2f, 0.95f)
        set(value) = sp.edit().putFloat(KEY_BG_ALPHA, value.coerceIn(0.2f, 0.95f)).apply()

    var languageMode: LanguageMode
        get() {
            val raw = sp.getString(KEY_LANGUAGE_MODE, LanguageMode.AUTO.name)
            return runCatching { LanguageMode.valueOf(raw ?: LanguageMode.AUTO.name) }
                .getOrDefault(LanguageMode.AUTO)
        }
        set(value) = sp.edit().putString(KEY_LANGUAGE_MODE, value.name).apply()

    var captureSource: CaptureSource
        get() {
            val raw = sp.getString(KEY_CAPTURE_SOURCE, CaptureSource.PLAYBACK_CAPTURE.name)
            return runCatching { CaptureSource.valueOf(raw ?: CaptureSource.PLAYBACK_CAPTURE.name) }
                .getOrDefault(CaptureSource.PLAYBACK_CAPTURE)
        }
        set(value) = sp.edit().putString(KEY_CAPTURE_SOURCE, value.name).apply()

    fun getRelativePos(isLandscape: Boolean): RelativePos {
        val xKey = if (isLandscape) KEY_LAND_RX else KEY_PORT_RX
        val yKey = if (isLandscape) KEY_LAND_RY else KEY_PORT_RY
        val defaultY = if (isLandscape) 0.86f else 0.78f
        return RelativePos(
            rx = sp.getFloat(xKey, 0.5f).coerceIn(0f, 1f),
            ry = sp.getFloat(yKey, defaultY).coerceIn(0f, 1f),
        )
    }

    fun saveRelativePos(isLandscape: Boolean, pos: RelativePos) {
        val xKey = if (isLandscape) KEY_LAND_RX else KEY_PORT_RX
        val yKey = if (isLandscape) KEY_LAND_RY else KEY_PORT_RY
        sp.edit()
            .putFloat(xKey, pos.rx.coerceIn(0f, 1f))
            .putFloat(yKey, pos.ry.coerceIn(0f, 1f))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "zimujun_overlay_prefs"
        private const val KEY_FONT_SP = "font_sp"
        private const val KEY_BG_ALPHA = "bg_alpha"
        private const val KEY_LANGUAGE_MODE = "language_mode"
        private const val KEY_CAPTURE_SOURCE = "capture_source"
        private const val KEY_PORT_RX = "port_rx"
        private const val KEY_PORT_RY = "port_ry"
        private const val KEY_LAND_RX = "land_rx"
        private const val KEY_LAND_RY = "land_ry"
    }
}
