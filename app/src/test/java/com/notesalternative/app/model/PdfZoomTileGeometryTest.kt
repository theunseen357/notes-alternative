package com.notesalternative.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

class PdfZoomTileGeometryTest {

    @Test
    fun zoomedPortraitA4AlignsSubPixelExactWithStrokeSpace() {
        val pdfW = 595f
        val pdfH = 842f
        val pageW = 1754
        val pageH = 2480
        val vpScale = 3.25f
        val vpOx = -1420.5f
        val vpOy = -2110.25f

        val tile = PdfZoomTileGeometry.computeTile(
            pdfWidthPt = pdfW,
            pdfHeightPt = pdfH,
            pageWidthPx = pageW,
            pageHeightPx = pageH,
            vpScale = vpScale,
            vpOffsetX = vpOx,
            vpOffsetY = vpOy,
            paneLeftPx = 0,
            paneTopPx = 0,
            paneRightPx = pageW,
            paneBottomPx = pageH,
        )
        assertNotNull(tile)
        tile!!

        // Tile must never exceed screen dimensions (constant RAM even at 3.25x zoom!)
        assertEquals(0, tile.tileLeft)
        assertEquals(0, tile.tileTop)
        assertEquals(pageW, tile.tileWidth)
        assertEquals(pageH, tile.tileHeight)

        // Verify arbitrary PDF point (u, v) maps to the exact same screen pixel as fit + viewport
        val fitScale = min(pageW / pdfW, pageH / pdfH)
        val fitDx = (pageW - pdfW * fitScale) / 2f
        val fitDy = (pageH - pdfH * fitScale) / 2f
        val u = 287.3f
        val v = 419.8f
        val expectedScreenX = vpOx + vpScale * (u * fitScale + fitDx)
        val expectedScreenY = vpOy + vpScale * (v * fitScale + fitDy)

        val actualScreenX = tile.tileLeft + (u * tile.totalScale + tile.matrixTranslateX)
        val actualScreenY = tile.tileTop + (v * tile.totalScale + tile.matrixTranslateY)

        assertEquals(expectedScreenX, actualScreenX, 0.001f)
        assertEquals(expectedScreenY, actualScreenY, 0.001f)
    }

    @Test
    fun landscapeSlidePdfPreservesVerticalLetterboxWhenZoomed() {
        val pdfW = 792f
        val pdfH = 612f
        val pageW = 1754
        val pageH = 2480
        val vpScale = 2.0f
        val vpOx = -400f
        val vpOy = -600f

        val tile = PdfZoomTileGeometry.computeTile(
            pdfWidthPt = pdfW,
            pdfHeightPt = pdfH,
            pageWidthPx = pageW,
            pageHeightPx = pageH,
            vpScale = vpScale,
            vpOffsetX = vpOx,
            vpOffsetY = vpOy,
            paneLeftPx = 0,
            paneTopPx = 0,
            paneRightPx = pageW,
            paneBottomPx = pageH,
        )
        assertNotNull(tile)
        tile!!

        val fitScale = min(pageW / pdfW, pageH / pdfH)
        val fitDy = (pageH - pdfH * fitScale) / 2f
        val expectedTop = vpOy + vpScale * fitDy
        assertTrue("Letterboxed landscape slide should start below y=0", tile.tileTop > 0)
        assertEquals(expectedTop, tile.tileTop + tile.matrixTranslateY, 0.001f)
    }

    @Test
    fun splitScreenBottomPaneAndContinuousScrollAlignExactly() {
        val pdfW = 595f
        val pdfH = 842f
        val pageW = 1754
        val a4H = 2480
        val paneTop = 1242
        val paneBottom = 2480
        val pageIdx = 2
        val pageOriginY = pageIdx * a4H.toFloat()
        val vpScale = 2.5f
        val vpOx = -800f
        // Scroll so page 2 is visible inside bottom split pane
        val vpOy = -(pageOriginY * vpScale) - 300f

        val tile = PdfZoomTileGeometry.computeTile(
            pdfWidthPt = pdfW,
            pdfHeightPt = pdfH,
            pageWidthPx = pageW,
            pageHeightPx = a4H,
            vpScale = vpScale,
            vpOffsetX = vpOx,
            vpOffsetY = vpOy,
            paneLeftPx = 0,
            paneTopPx = paneTop,
            paneRightPx = pageW,
            paneBottomPx = paneBottom,
            pageOriginYPx = pageOriginY,
        )
        assertNotNull(tile)
        tile!!

        assertEquals(paneTop, tile.tileTop)
        assertEquals(paneBottom - paneTop, tile.tileHeight)

        val fitScale = min(pageW / pdfW, a4H / pdfH)
        val fitDx = (pageW - pdfW * fitScale) / 2f
        val fitDy = (a4H - pdfH * fitScale) / 2f
        val u = 150f
        val v = 220f
        val expectedX = vpOx + vpScale * (u * fitScale + fitDx)
        val expectedY = paneTop + vpOy + vpScale * (pageOriginY + v * fitScale + fitDy)

        assertEquals(expectedX, tile.tileLeft + u * tile.totalScale + tile.matrixTranslateX, 0.001f)
        assertEquals(expectedY, tile.tileTop + v * tile.totalScale + tile.matrixTranslateY, 0.001f)
    }

    @Test
    fun partialDirtyRectExtractsExactCachedSubRectAndOffscreenReturnsNull() {
        val full = PdfZoomTileGeometry.computeTile(
            pdfWidthPt = 595f,
            pdfHeightPt = 842f,
            pageWidthPx = 1754,
            pageHeightPx = 2480,
            vpScale = 3.0f,
            vpOffsetX = -500f,
            vpOffsetY = -700f,
            paneLeftPx = 0,
            paneTopPx = 0,
            paneRightPx = 1754,
            paneBottomPx = 2480,
        )!!

        val dirty = PdfZoomTileGeometry.computeTile(
            pdfWidthPt = 595f,
            pdfHeightPt = 842f,
            pageWidthPx = 1754,
            pageHeightPx = 2480,
            vpScale = 3.0f,
            vpOffsetX = -500f,
            vpOffsetY = -700f,
            paneLeftPx = 0,
            paneTopPx = 0,
            paneRightPx = 1754,
            paneBottomPx = 2480,
            clipLeftPx = 420,
            clipTopPx = 610,
            clipRightPx = 780,
            clipBottomPx = 890,
        )!!

        assertEquals(420, dirty.tileLeft)
        assertEquals(610, dirty.tileTop)
        assertEquals(360, dirty.tileWidth)
        assertEquals(280, dirty.tileHeight)

        val crop = PdfZoomTileGeometry.computeCachedSubRect(full, dirty)
        assertNotNull(crop)
        assertEquals(420, crop!!.srcLeft)
        assertEquals(610, crop.srcTop)
        assertEquals(780, crop.srcRight)
        assertEquals(890, crop.srcBottom)

        // Off-screen continuous page returns null cleanly
        val offscreen = PdfZoomTileGeometry.computeTile(
            pdfWidthPt = 595f,
            pdfHeightPt = 842f,
            pageWidthPx = 1754,
            pageHeightPx = 2480,
            vpScale = 2.0f,
            vpOffsetX = 0f,
            vpOffsetY = 0f,
            paneLeftPx = 0,
            paneTopPx = 0,
            paneRightPx = 1754,
            paneBottomPx = 2480,
            pageOriginYPx = 5 * 2480f,
        )
        assertNull(offscreen)
    }
}
