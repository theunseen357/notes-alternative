package com.notesalternative.app

import com.notesalternative.app.model.ViewportState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportStateTest {

    @Test
    public fun identityViewportMapsOneToOne() {
        val vp = ViewportState.IDENTITY
        assertFalse(vp.isZoomed)
        assertEquals(123.5f, vp.screenToPageX(123.5f), 0.001f)
        assertEquals(456.25f, vp.screenToPageY(456.25f), 0.001f)
        assertEquals(123.5f, vp.pageToScreenX(123.5f), 0.001f)
        assertEquals(456.25f, vp.pageToScreenY(456.25f), 0.001f)
    }

    @Test
    public fun pinchZoomKeepsFocalPointAnchoredAndClampsScale() {
        val viewW = 1000f
        val viewH = 1400f
        val focusX = 400f
        val focusY = 600f

        val zoomed = ViewportState.IDENTITY.zoomAndPan(
            scaleFactor = 2.0f,
            focusX = focusX,
            focusY = focusY,
            panDx = 0f,
            panDy = 0f,
            viewW = viewW,
            viewH = viewH,
        )
        assertTrue(zoomed.isZoomed)
        assertEquals(2.0f, zoomed.scale, 0.001f)
        // Page point under (400, 600) must still map to screen (400, 600)
        assertEquals(focusX, zoomed.pageToScreenX(focusX), 0.01f)
        assertEquals(focusY, zoomed.pageToScreenY(focusY), 0.01f)
        assertEquals(focusX, zoomed.screenToPageX(focusX), 0.01f)
        assertEquals(focusY, zoomed.screenToPageY(focusY), 0.01f)

        // Cannot exceed MAX_SCALE (4x) or go below MIN_SCALE (1x)
        val over = zoomed.zoomAndPan(5.0f, focusX, focusY, 0f, 0f, viewW, viewH)
        assertEquals(ViewportState.MAX_SCALE, over.scale, 0.001f)

        val under = zoomed.zoomAndPan(0.1f, focusX, focusY, 50f, 50f, viewW, viewH)
        assertEquals(ViewportState.IDENTITY, under)
    }

    @Test
    public fun panOffsetClampsInsidePageEdges() {
        val vp = ViewportState(scale = 2f, offsetX = 500f, offsetY = -9999f).clamped(1000f, 1400f)
        assertEquals(0f, vp.offsetX, 0.001f)
        assertEquals(-1400f, vp.offsetY, 0.001f)
    }

    @Test
    public fun splitScreenAllowsVerticalPanAtOneXWhenContentExceedsViewHeight() {
        val viewW = 1860f
        val viewH = 1150f
        val contentH = 2368f

        val panned = ViewportState.IDENTITY.zoomAndPan(
            scaleFactor = 1.0f,
            focusX = 930f,
            focusY = 500f,
            panDx = -200f,
            panDy = -600f,
            viewW = viewW,
            viewH = viewH,
            contentH = contentH,
        )
        assertEquals(1.0f, panned.scale, 0.001f)
        assertFalse(panned.isScaled)
        assertTrue(panned.isZoomed)
        assertEquals(0f, panned.offsetX, 0.001f)
        assertEquals(-600f, panned.offsetY, 0.001f)
        assertEquals(700f, panned.screenToPageY(100f), 0.01f)

        val clampedBottom = panned.zoomAndPan(
            scaleFactor = 1.0f,
            focusX = 930f,
            focusY = 500f,
            panDx = 0f,
            panDy = -5000f,
            viewW = viewW,
            viewH = viewH,
            contentH = contentH,
        )
        assertEquals(viewH - contentH, clampedBottom.offsetY, 0.001f)

        val zoomedSplit = ViewportState.IDENTITY.zoomAndPan(
            scaleFactor = 2.0f,
            focusX = 500f,
            focusY = 400f,
            panDx = 0f,
            panDy = -9000f,
            viewW = viewW,
            viewH = viewH,
            contentH = contentH,
        )
        assertEquals(2.0f, zoomedSplit.scale, 0.001f)
        assertEquals(viewH - contentH * 2f, zoomedSplit.offsetY, 0.001f)
    }

    @Test
    fun restZoomDetentSnapsNearOneXAndPreservesContinuousScroll() {
        val viewW = 1754f
        val viewH = 2480f

        // Single A4 page: 1.05x snaps crisply back to IDENTITY (1.0x, 0, 0)
        val slightZoom = ViewportState(scale = 1.05f, offsetX = -42f, offsetY = -80f)
        assertEquals(ViewportState.IDENTITY, slightZoom.snapToRestDetent(viewW, viewH))

        // Above detent threshold (1.12x): remains untouched
        val realZoom = ViewportState(scale = 1.12f, offsetX = -100f, offsetY = -120f)
        assertEquals(realZoom, realZoom.snapToRestDetent(viewW, viewH))

        // Continuous Scroll (3 pages tall): 1.05x snaps to 1.0x & offsetX=0 while keeping scroll position
        val contentH = viewH * 3f
        val contSlightZoom = ViewportState(scale = 1.05f, offsetX = -30f, offsetY = -2600f)
        val snappedCont = contSlightZoom.snapToRestDetent(viewW, viewH, contentH)
        assertEquals(1.0f, snappedCont.scale, 0.001f)
        assertEquals(0f, snappedCont.offsetX, 0.001f)
        assertTrue("Continuous scroll offset must be preserved on 100% snap", snappedCont.offsetY < -2000f)
    }

    @Test
    fun miniMapRectReflectsVisibleFractionAtAnyZoom() {
        val viewW = 1000f
        val viewH = 1400f
        val full = ViewportState.IDENTITY.computeMiniMapRect(viewW, viewH)
        assertEquals(0f, full.leftFrac, 0.001f)
        assertEquals(0f, full.topFrac, 0.001f)
        assertEquals(1f, full.rightFrac, 0.001f)
        assertEquals(1f, full.bottomFrac, 0.001f)

        // 2x zoom centered in the middle of the page -> visible box is [0.25..0.75] on both axes
        val mid2x = ViewportState(scale = 2.0f, offsetX = -500f, offsetY = -700f)
        val r = mid2x.computeMiniMapRect(viewW, viewH)
        assertEquals(0.25f, r.leftFrac, 0.01f)
        assertEquals(0.75f, r.rightFrac, 0.01f)
        assertEquals(0.25f, r.topFrac, 0.01f)
        assertEquals(0.75f, r.bottomFrac, 0.01f)
    }
}
