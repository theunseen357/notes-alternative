package com.notesalternative.app

import com.notesalternative.app.model.SplitScreenGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitScreenGeometryTest {

    @Test
    fun clampAndCenterSnapBehavePredictably() {
        assertEquals(SplitScreenGeometry.DEFAULT_RATIO, SplitScreenGeometry.clampRatio(Float.NaN), 0.0001f)
        assertEquals(SplitScreenGeometry.MIN_RATIO, SplitScreenGeometry.clampRatio(0.05f), 0.0001f)
        assertEquals(SplitScreenGeometry.MAX_RATIO, SplitScreenGeometry.clampRatio(0.95f), 0.0001f)
        assertEquals(0.35f, SplitScreenGeometry.clampRatio(0.35f), 0.0001f)

        // Gentle magnetic snap within ±2.5% of 50/50
        assertEquals(0.50f, SplitScreenGeometry.snapRatioToCenter(0.515f), 0.0001f)
        assertEquals(0.50f, SplitScreenGeometry.snapRatioToCenter(0.482f), 0.0001f)
        assertEquals(0.62f, SplitScreenGeometry.snapRatioToCenter(0.62f), 0.0001f)
    }

    @Test
    fun computeDividerYAndRoundTripRatioStayAccurateOnA4Canvas() {
        val canvasH = 2480
        val topBarH = 74
        val botBarH = 98
        val usableH = canvasH - topBarH - botBarH // 2308

        val midY = SplitScreenGeometry.computeDividerY(canvasH, topBarH, botBarH, 0.50f)
        assertEquals(topBarH + usableH / 2, midY)

        val top30Y = SplitScreenGeometry.computeDividerY(canvasH, topBarH, botBarH, 0.30f)
        val roundTrip30 = SplitScreenGeometry.computeRatioFromDividerY(top30Y, canvasH, topBarH, botBarH, snapCenter = true)
        assertEquals(0.30f, roundTrip30, 0.005f)

        val top72Y = SplitScreenGeometry.computeDividerY(canvasH, topBarH, botBarH, 0.72f)
        val roundTrip72 = SplitScreenGeometry.computeRatioFromDividerY(top72Y, canvasH, topBarH, botBarH, snapCenter = true)
        assertEquals(0.72f, roundTrip72, 0.005f)

        // Dragging past extreme top/bottom always preserves minimum pane height
        val clampedTopY = SplitScreenGeometry.computeDividerY(canvasH, topBarH, botBarH, 0.01f, minPaneHeightPx = 220)
        assertTrue(clampedTopY - topBarH >= 220)

        val clampedBotY = SplitScreenGeometry.computeDividerY(canvasH, topBarH, botBarH, 0.99f, minPaneHeightPx = 220)
        assertTrue(canvasH - (clampedBotY + botBarH) >= 220)
    }

    @Test
    fun formatRatioLabelShowsBalancedPercentages() {
        assertEquals("50% / 50%", SplitScreenGeometry.formatRatioLabel(0.50f))
        assertEquals("35% / 65%", SplitScreenGeometry.formatRatioLabel(0.35f))
        assertEquals("82% / 18%", SplitScreenGeometry.formatRatioLabel(0.95f))
        assertEquals("18% / 82%", SplitScreenGeometry.formatRatioLabel(0.05f))
    }
}
