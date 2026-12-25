package com.zimujun.app.overlay

import kotlin.math.roundToInt

/**
 * 归一化相对坐标（0f..1f），用于横竖屏切换时保持字幕在安全区内的相对位置不越界。
 */
data class RelativePos(val rx: Float, val ry: Float)

/**
 * 当前屏幕尺寸及系统栏/刘海/手势条安全内边距（像素）。
 */
data class ScreenBounds(
    val widthPx: Int,
    val heightPx: Int,
    val insetLeft: Int = 0,
    val insetTop: Int = 0,
    val insetRight: Int = 0,
    val insetBottom: Int = 0,
)

/**
 * 屏幕绝对像素坐标（左上角原点）。
 */
data class PixelPos(val x: Int, val y: Int)

/**
 * 纯 Kotlin 横竖屏比例坐标计算器，严格钳制在屏幕安全区内。
 */
object OverlayPositionCalculator {

    fun toPixelPos(
        rel: RelativePos,
        bounds: ScreenBounds,
        viewW: Int,
        viewH: Int,
    ): PixelPos {
        val safeViewW = viewW.coerceAtLeast(0)
        val safeViewH = viewH.coerceAtLeast(0)
        val maxX = (bounds.widthPx - bounds.insetRight - safeViewW).coerceAtLeast(bounds.insetLeft)
        val maxY = (bounds.heightPx - bounds.insetBottom - safeViewH).coerceAtLeast(bounds.insetTop)
        val spanX = (maxX - bounds.insetLeft).coerceAtLeast(0)
        val spanY = (maxY - bounds.insetTop).coerceAtLeast(0)

        val rx = rel.rx.coerceIn(0f, 1f)
        val ry = rel.ry.coerceIn(0f, 1f)
        val x = (bounds.insetLeft + rx * spanX).roundToInt().coerceIn(bounds.insetLeft, maxX)
        val y = (bounds.insetTop + ry * spanY).roundToInt().coerceIn(bounds.insetTop, maxY)
        return PixelPos(x, y)
    }

    fun toRelativePos(
        x: Int,
        y: Int,
        bounds: ScreenBounds,
        viewW: Int,
        viewH: Int,
    ): RelativePos {
        val safeViewW = viewW.coerceAtLeast(0)
        val safeViewH = viewH.coerceAtLeast(0)
        val maxX = (bounds.widthPx - bounds.insetRight - safeViewW).coerceAtLeast(bounds.insetLeft)
        val maxY = (bounds.heightPx - bounds.insetBottom - safeViewH).coerceAtLeast(bounds.insetTop)
        val spanX = (maxX - bounds.insetLeft).coerceAtLeast(1)
        val spanY = (maxY - bounds.insetTop).coerceAtLeast(1)

        val rx = ((x - bounds.insetLeft).toFloat() / spanX.toFloat()).coerceIn(0f, 1f)
        val ry = ((y - bounds.insetTop).toFloat() / spanY.toFloat()).coerceIn(0f, 1f)
        return RelativePos(rx, ry)
    }

    fun clampAnchorPos(
        x: Int,
        y: Int,
        bounds: ScreenBounds,
        anchorW: Int,
        anchorH: Int,
    ): PixelPos {
        val maxX = (bounds.widthPx - bounds.insetRight - anchorW.coerceAtLeast(0))
            .coerceAtLeast(bounds.insetLeft)
        val maxY = (bounds.heightPx - bounds.insetBottom - anchorH.coerceAtLeast(0))
            .coerceAtLeast(bounds.insetTop)
        return PixelPos(
            x = x.coerceIn(bounds.insetLeft, maxX),
            y = y.coerceIn(bounds.insetTop, maxY),
        )
    }
}
