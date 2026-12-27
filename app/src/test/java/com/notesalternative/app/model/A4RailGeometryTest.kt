package com.notesalternative.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class A4RailGeometryTest {

    @Test
    fun booxGo103PortraitProducesExactIsoA4SheetAnd106PxRail() {
        val m = A4RailGeometry.computeMetrics(1860, 2480)
        assertEquals(106, m.railWidthPx)
        assertEquals(1754, m.pageWidthPx)
        assertEquals(2480, m.pageHeightPx)
        assertEquals(1860, m.railWidthPx + m.pageWidthPx)
        assertTrue(
            "Expected exact ISO 216 A4 ratio (sqrt(2) = 1.4142), got ${m.pageAspectRatio}",
            abs(m.pageAspectRatio - sqrt(2.0)) < 0.001,
        )
    }

    @Test
    fun portraitClampsRailWidthOnNarrowOrUltraWideAspectScreens() {
        val narrow = A4RailGeometry.computeMetrics(1080, 2400)
        assertEquals(A4RailGeometry.MIN_PORTRAIT_RAIL_PX, narrow.railWidthPx)
        assertEquals(1080, narrow.railWidthPx + narrow.pageWidthPx)

        val squareish = A4RailGeometry.computeMetrics(2000, 2200)
        assertEquals(A4RailGeometry.MAX_PORTRAIT_RAIL_PX, squareish.railWidthPx)
        assertEquals(2000, squareish.railWidthPx + squareish.pageWidthPx)
    }

    @Test
    fun landscapeUsesCompactBoundedRailWidth() {
        val landscape = A4RailGeometry.computeMetrics(2480, 1860)
        assertTrue(landscape.railWidthPx in A4RailGeometry.MIN_LANDSCAPE_RAIL_PX..A4RailGeometry.MAX_LANDSCAPE_RAIL_PX)
        assertEquals(2480, landscape.railWidthPx + landscape.pageWidthPx)
        assertEquals(1860, landscape.pageHeightPx)
    }

    @Test
    fun zeroDimensionsFallbackToGo103ExactA4() {
        val fallback = A4RailGeometry.computeMetrics(0, 0)
        assertEquals(106, fallback.railWidthPx)
        assertEquals(1754, fallback.pageWidthPx)
        assertEquals(2480, fallback.pageHeightPx)
    }
}
