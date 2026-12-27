package com.notesalternative.app

import com.notesalternative.app.data.ShapeCodec
import com.notesalternative.app.model.PagePreviewGeometry
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.TemplateRenderer
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.shape.NormalPencilShape
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.data.TouchPointList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PagePreviewGeometryTest {

    @Test
    fun resolveSaveDimensions_replacesStalePreRailOrLandscapeWidthWithLiveCanvas() {
        // Legacy pre-Side-Rail 1860px page edited on 1754x2480 ISO A4 canvas -> saves exact 1754x2480
        val (w1, h1) = PagePreviewGeometry.resolveSaveDimensions(
            canvasWidthPx = 1754,
            canvasHeightPx = 2480,
            logicalPageHeightPx = 0,
            existingPageWidthPx = 1860,
            existingPageHeightPx = 2480,
        )
        assertEquals(1754, w1)
        assertEquals(2480, h1)

        // Split-screen mode uses logicalPageHeightPx (2480) instead of half-pane height
        val (w2, h2) = PagePreviewGeometry.resolveSaveDimensions(
            canvasWidthPx = 1754,
            canvasHeightPx = 1220,
            logicalPageHeightPx = 2480,
            existingPageWidthPx = 1754,
            existingPageHeightPx = 2480,
        )
        assertEquals(1754, w2)
        assertEquals(2480, h2)
    }

    @Test
    fun resolveEffectivePageDimensions_prioritizesLiveEditorAndNormalizesLegacy1860() {
        // Live Page Overview override ALWAYS wins over stale page dims
        val (ow, oh) = PagePreviewGeometry.resolveEffectivePageDimensions(
            pageWidthPx = 1860,
            pageHeightPx = 2480,
            editorOverrideW = 1754,
            editorOverrideH = 2480,
            deviceMeasuredW = 1754,
            deviceMeasuredH = 2480,
        )
        assertEquals(1754, ow)
        assertEquals(2480, oh)

        // Library cover normalizes legacy 1860x2480 to measured 1754x2480
        val (lw, lh) = PagePreviewGeometry.resolveEffectivePageDimensions(
            pageWidthPx = 1860,
            pageHeightPx = 2480,
            editorOverrideW = 0,
            editorOverrideH = 0,
            deviceMeasuredW = 1754,
            deviceMeasuredH = 2480,
        )
        assertEquals(1754, lw)
        assertEquals(2480, lh)

        // Missing page dims fall back to measured device canvas
        val (mw, mh) = PagePreviewGeometry.resolveEffectivePageDimensions(
            pageWidthPx = 0,
            pageHeightPx = 0,
            editorOverrideW = 0,
            editorOverrideH = 0,
            deviceMeasuredW = 1754,
            deviceMeasuredH = 2420,
        )
        assertEquals(1754, mw)
        assertEquals(2420, mh)
    }

    @Test
    fun computeThumbnailPixelSize_preservesUniformScaleAcrossAspectRatios() {
        // Exact ISO A4 1754x2480 -> 540x764
        val (twA4, thA4) = PagePreviewGeometry.computeThumbnailPixelSize(1754, 2480)
        assertEquals(540, twA4)
        assertEquals(764, thA4)

        // Slightly shorter canvas (e.g. system bar visible) stays uniform sx == sy
        val (twShort, thShort) = PagePreviewGeometry.computeThumbnailPixelSize(1754, 2400)
        val sx = twShort.toFloat() / 1754f
        val sy = thShort.toFloat() / 2400f
        assertTrue("sx and sy must match within 0.2%", abs(sx - sy) / sx < 0.002f)
    }

    @Test
    fun thumbnailGridAndDecodedInkAlignExactlyAcrossAllGridSizes() {
        val testCanvasSizes = listOf(1754 to 2480, 1754 to 2420, 1404 to 1872)
        val gridTemplates = listOf(PageTemplate.GRID, PageTemplate.MEDIUM_GRID, PageTemplate.SMALL_GRID)

        for ((editorW, editorH) in testCanvasSizes) {
            val (thumbW, thumbH) = PagePreviewGeometry.computeThumbnailPixelSize(editorW, editorH)
            val sx = thumbW.toFloat() / editorW.toFloat()
            val sy = thumbH.toFloat() / editorH.toFloat()

            for (tpl in gridTemplates) {
                val g = TemplateRenderer.computeTemplateGridForPage(editorW, editorH, tpl)
                assertNotNull("GridLayout must exist for $tpl", g)
                g!!

                // Place strokes directly on top-left, center, and bottom-right grid intersections
                val sampleCols = listOf(0, g.cols / 2, g.cols)
                val sampleRows = listOf(0, g.rows / 2, g.rows)
                val shapes = mutableListOf<com.notesalternative.app.pen.shape.Shape>()
                val expectedThumbCoords = mutableListOf<Pair<Float, Float>>()

                for (c in sampleCols) {
                    for (r in sampleRows) {
                        val px = g.left + c * g.step
                        val py = g.top + r * g.step
                        val pts = TouchPointList().apply {
                            add(TouchPoint(px, py, 0.5f, 1f, 100L))
                            add(TouchPoint(px + g.step, py, 0.5f, 1f, 120L))
                        }
                        val shape = NormalPencilShape()
                            .setShapeType(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                            .setStrokeColor(0xFF000000.toInt())
                            .setStrokeWidth(0.35f)
                            .setTouchPointList(pts)
                        shapes += shape
                        expectedThumbCoords += (px * sx) to (py * sy)
                    }
                }

                val blob = ShapeCodec.encodeShapes(shapes)
                val decoded = ShapeCodec.decodeCompactStrokes(blob, sx, sy, 0.36f)
                assertEquals(shapes.size, decoded.size)

                for (i in decoded.indices) {
                    val (expX, expY) = expectedThumbCoords[i]
                    assertEquals("Grid-to-ink X mismatch for $tpl on ${editorW}x$editorH", expX, decoded[i].xy[0], 0.001f)
                    assertEquals("Grid-to-ink Y mismatch for $tpl on ${editorW}x$editorH", expY, decoded[i].xy[1], 0.001f)
                }
            }
        }
    }

    @Test
    fun computeThumbnailStrokeWidthPx_preservesJetBlackCoreOnThinPensAndDistinguishesWidths() {
        val sx = 540f / 1754f
        val w035 = PagePreviewGeometry.computeThumbnailStrokeWidthPx(0.35f, sx, isMarker = false)
        val w050 = PagePreviewGeometry.computeThumbnailStrokeWidthPx(0.50f, sx, isMarker = false)
        val w100 = PagePreviewGeometry.computeThumbnailStrokeWidthPx(1.00f, sx, isMarker = false)
        val wMarker = PagePreviewGeometry.computeThumbnailStrokeWidthPx(4.00f, sx, isMarker = true)

        assertTrue("0.35mm pen must be >= 2.35px so 4-col downscaling keeps #000000 core", w035 >= 2.35f)
        assertTrue("0.50mm pen should render visibly bolder than 0.35mm", w050 > w035)
        assertTrue("1.00mm pen should render visibly bolder than 0.50mm", w100 > w050)
        assertTrue("4.00mm highlighter should remain broad", wMarker >= 12f)
    }
}
