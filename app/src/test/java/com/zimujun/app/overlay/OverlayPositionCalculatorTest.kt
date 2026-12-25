package com.zimujun.app.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayPositionCalculatorTest {

    @Test
    fun mapsRelativePositionAndClampsAcrossPortraitToLandscape() {
        val portrait = ScreenBounds(1264, 2800, insetLeft = 0, insetTop = 120, insetRight = 0, insetBottom = 80)
        val landscape = ScreenBounds(2800, 1264, insetLeft = 120, insetTop = 48, insetRight = 80, insetBottom = 60)
        val viewW = 900
        val viewH = 140

        val rel = RelativePos(rx = 0.5f, ry = 0.85f)
        val pPort = OverlayPositionCalculator.toPixelPos(rel, portrait, viewW, viewH)
        assertTrue(pPort.x in portrait.insetLeft..(portrait.widthPx - portrait.insetRight - viewW))
        assertTrue(pPort.y in portrait.insetTop..(portrait.heightPx - portrait.insetBottom - viewH))

        val pLand = OverlayPositionCalculator.toPixelPos(rel, landscape, viewW, viewH)
        assertTrue(pLand.x in landscape.insetLeft..(landscape.widthPx - landscape.insetRight - viewW))
        assertTrue(pLand.y in landscape.insetTop..(landscape.heightPx - landscape.insetBottom - viewH))
    }

    @Test
    fun handlesViewLargerThanUsableHeightWithoutNegativeCoords() {
        val tinyBounds = ScreenBounds(400, 300, insetLeft = 10, insetTop = 20, insetRight = 10, insetBottom = 20)
        val pos = OverlayPositionCalculator.toPixelPos(RelativePos(0.5f, 0.5f), tinyBounds, viewW = 500, viewH = 400)
        assertEquals(PixelPos(10, 20), pos)
    }

    @Test
    fun roundTripPixelToRelativeIsStable() {
        val bounds = ScreenBounds(1264, 2800, insetLeft = 0, insetTop = 100, insetRight = 0, insetBottom = 60)
        val viewW = 1000
        val viewH = 120
        val original = PixelPos(130, 1950)
        val rel = OverlayPositionCalculator.toRelativePos(original.x, original.y, bounds, viewW, viewH)
        val back = OverlayPositionCalculator.toPixelPos(rel, bounds, viewW, viewH)
        assertTrue(kotlin.math.abs(back.x - original.x) <= 1)
        assertTrue(kotlin.math.abs(back.y - original.y) <= 1)
    }

    @Test
    fun clampsUnlockAnchorInsideInsets() {
        val bounds = ScreenBounds(2800, 1264, insetLeft = 120, insetTop = 48, insetRight = 80, insetBottom = 60)
        val leftClamped = OverlayPositionCalculator.clampAnchorPos(-50, -20, bounds, anchorW = 120, anchorH = 80)
        assertEquals(PixelPos(120, 48), leftClamped)

        val rightClamped = OverlayPositionCalculator.clampAnchorPos(5000, 5000, bounds, anchorW = 120, anchorH = 80)
        assertEquals(PixelPos(2800 - 80 - 120, 1264 - 60 - 80), rightClamped)
    }
}
