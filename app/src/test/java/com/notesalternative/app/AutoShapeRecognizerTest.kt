package com.notesalternative.app

import com.notesalternative.app.model.AutoShapeRecognizer
import com.notesalternative.app.model.AutoShapeRecognizer.Pt
import com.notesalternative.app.model.AutoShapeRecognizer.RecognizedKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class AutoShapeRecognizerTest {

    @Test
    fun recognizesHorizontalLineAndSnapsFlat() {
        // Slightly tilted 3-degree line + trailing dwell jitter at the end
        val pts = mutableListOf<Pt>()
        for (i in 0..30) {
            val t = i / 30f
            val x = 100f + t * 400f
            val y = 200f + t * 18f + sin(i.toDouble()).toFloat() * 3f
            pts += Pt(x, y)
        }
        repeat(8) { pts += Pt(500f, 218f) }

        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.LINE, res!!.kind)
        // Snapped perfectly horizontal (same y start & end)
        assertEquals(res.points.first().y, res.points.last().y, 0.01f)
    }

    @Test
    fun recognizesVerticalLineAndSnapsStraight() {
        val pts = (0..25).map { i ->
            val t = i / 25f
            Pt(300f + t * 10f, 100f + t * 350f)
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.LINE, res!!.kind)
        assertEquals(res.points.first().x, res.points.last().x, 0.01f)
    }

    @Test
    fun recognizesDiagonalLineWithoutForcingOrthogonal() {
        val pts = (0..30).map { i ->
            val t = i / 30f
            Pt(100f + t * 300f, 100f + t * 250f)
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.LINE, res!!.kind)
        assertTrue(abs(res.points.last().x - res.points.first().x) > 250f)
        assertTrue(abs(res.points.last().y - res.points.first().y) > 200f)
    }

    @Test
    fun recognizesPerfectAndHandDrawnCircle() {
        val pts = (0..64).map { i ->
            val angle = 2.0 * PI * i / 64.0
            val jitter = sin(i * 3.0).toFloat() * 4f
            Pt(
                400f + (120f + jitter) * cos(angle).toFloat(),
                400f + (116f + jitter) * sin(angle).toFloat(),
            )
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.CIRCLE, res!!.kind)
        assertTrue(res.points.size >= 60)
    }

    @Test
    fun recognizesEllipse() {
        val pts = (0..64).map { i ->
            val angle = 2.0 * PI * i / 64.0
            Pt(
                500f + 220f * cos(angle).toFloat(),
                300f + 100f * sin(angle).toFloat(),
            )
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.ELLIPSE, res!!.kind)
    }

    @Test
    fun recognizesSquare() {
        val pts = sampleBox(200f, 200f, 420f, 412f)
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.SQUARE, res!!.kind)
        val xs = res.points.map { it.x }
        val ys = res.points.map { it.y }
        assertEquals(xs.max() - xs.min(), ys.max() - ys.min(), 0.5f)
    }

    @Test
    fun recognizesRectangle() {
        val pts = sampleBox(100f, 150f, 520f, 340f)
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.RECTANGLE, res!!.kind)
    }

    @Test
    fun rejectsWavyHandwritingScribble() {
        val pts = (0..50).map { i ->
            Pt(100f + i * 8f, 300f + sin(i * 0.7).toFloat() * 65f)
        }
        assertNull(AutoShapeRecognizer.recognize(pts))
    }

    @Test
    fun recognizesLiveCircleSnapshotWithHeavyTrailingDwellJitter() {
        val pts = mutableListOf<Pt>()
        for (i in 0..60) {
            val angle = 2.0 * PI * i / 60.0
            pts += Pt(500f + 130f * cos(angle).toFloat(), 500f + 130f * sin(angle).toFloat())
        }
        // Simulate pen resting motionless on screen for 600ms generating 25 jitter samples
        repeat(25) { i ->
            pts += Pt(630f + (i % 3) * 1.0f, 500f + ((i + 1) % 3) * 1.0f)
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.CIRCLE, res!!.kind)
    }

    @Test
    fun recognizesSingleBarbHorizontalArrowAndSnapsFlat() {
        val pts = mutableListOf<Pt>()
        // Slightly tilted 2-degree horizontal shaft
        for (i in 0..24) {
            val t = i / 24f
            pts += Pt(100f + t * 320f, 200f + t * 10f)
        }
        // Single backward barb flaring upward
        for (i in 1..8) {
            val t = i / 8f
            pts += Pt(420f - t * 48f, 210f - t * 32f)
        }
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.ARROW, res!!.kind)
        assertNotNull(res.arrowTip)
        assertEquals(res.points.first().y, res.arrowTip!!.y, 0.01f)
        assertTrue(res.arrowTip!!.x > res.points.first().x + 280f)
    }

    @Test
    fun recognizesFullVHeadDiagonalArrowAndSupportsInteractiveDrag() {
        val pts = mutableListOf<Pt>()
        // Diagonal shaft from (100, 100) to (380, 320)
        for (i in 0..24) {
            val t = i / 24f
            pts += Pt(100f + t * 280f, 100f + t * 220f)
        }
        // Left barb -> back to tip -> right barb
        for (i in 1..6) {
            val t = i / 6f
            pts += Pt(380f - t * 50f, 320f - t * 12f)
        }
        for (i in 1..6) {
            val t = i / 6f
            pts += Pt(330f + t * 50f, 308f + t * 12f)
        }
        for (i in 1..6) {
            val t = i / 6f
            pts += Pt(380f - t * 22f, 320f - t * 48f)
        }

        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.ARROW, res!!.kind)

        val tpl = com.onyx.android.sdk.pen.data.TouchPointList()
        pts.forEachIndexed { idx, p ->
            tpl.add(com.onyx.android.sdk.data.note.TouchPoint(p.x, p.y, 0.5f, 1.0f, 1000L + idx * 5L))
        }
        val live = AutoShapeRecognizer.recognizeInteractive(tpl)
        assertNotNull(live)
        assertEquals(RecognizedKind.ARROW, live!!.kind)

        // Drag tip nearly straight down -> should snap VERTICAL
        val dragged = AutoShapeRecognizer.updateInteractiveTip(live, live.anchorX + 4f, live.anchorY + 340f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.VERTICAL, dragged.snapOrientation)
        assertEquals(live.anchorX, dragged.endX, 0.01f)
        val built = AutoShapeRecognizer.buildTouchPoints(dragged)
        assertTrue(built.size() >= 30)
    }

    @Test
    fun recognizesEquilateralTriangle() {
        val v0 = Pt(300f, 120f)
        val v1 = Pt(460f, 397f)
        val v2 = Pt(140f, 397f)
        val pts = sampleTriangleStroke(v0, v1, v2)
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.TRIANGLE, res!!.kind)
        assertEquals(3, res.triangleVertices.size)
    }

    @Test
    fun recognizesRightTriangleAndSupportsInteractiveReshape() {
        // Right triangle visits only 3 quadrants around bbox center — must still recognize cleanly!
        val v0 = Pt(120f, 120f)
        val v1 = Pt(380f, 120f)
        val v2 = Pt(120f, 340f)
        val pts = sampleTriangleStroke(v0, v1, v2)

        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.TRIANGLE, res!!.kind)
        assertEquals(3, res.triangleVertices.size)

        val tpl = com.onyx.android.sdk.pen.data.TouchPointList()
        pts.forEachIndexed { idx, p ->
            tpl.add(com.onyx.android.sdk.data.note.TouchPoint(p.x, p.y, 0.5f, 1.0f, 1000L + idx * 5L))
        }
        val live = AutoShapeRecognizer.recognizeInteractive(tpl)
        assertNotNull(live)
        assertEquals(RecognizedKind.TRIANGLE, live!!.kind)
        assertEquals(3, live.triNormPts.size)

        val reshaped = AutoShapeRecognizer.updateInteractiveTip(live, live.endX + 120f, live.endY + 80f)
        assertEquals(RecognizedKind.TRIANGLE, reshaped.kind)
        val built = AutoShapeRecognizer.buildTouchPoints(reshaped)
        assertTrue(built.size() >= 24)
    }

    @Test
    fun recognizesContinuousChevronArrowDrawnWithoutLiftingPen() {
        // Matches the user's continuous single-stroke chevron arrow:
        // tail -> inner shaft end -> right wing tip -> outer apex -> left wing tip
        val pts = mutableListOf<Pt>()
        fun seg(ax: Float, ay: Float, bx: Float, by: Float, steps: Int, includeFirst: Boolean) {
            val start = if (includeFirst) 0 else 1
            for (i in start..steps) {
                val t = i / steps.toFloat()
                pts += Pt(ax + (bx - ax) * t, ay + (by - ay) * t)
            }
        }
        seg(100f, 340f, 200f, 130f, 20, true)   // shaft up-right
        seg(200f, 130f, 232f, 178f, 8, false)   // dip down-right to right wing
        seg(232f, 178f, 224f, 60f, 12, false)   // shoot up to outer apex
        seg(224f, 60f, 138f, 124f, 10, false)   // sweep down-left to left wing

        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.ARROW, res!!.kind)
        assertNotNull(res.arrowTip)
        // Outer apex should be recognized as the tip near (224, 60)
        assertTrue(res.arrowTip!!.y < 85f)
        assertTrue(res.arrowTip!!.x > 205f)
    }

    @Test
    fun recognizesCompactContinuousChevronArrow() {
        // Compact version of the continuous single-stroke chevron arrow
        val pts = mutableListOf<Pt>()
        fun seg(ax: Float, ay: Float, bx: Float, by: Float, steps: Int, includeFirst: Boolean) {
            val start = if (includeFirst) 0 else 1
            for (i in start..steps) {
                val t = i / steps.toFloat()
                pts += Pt(ax + (bx - ax) * t, ay + (by - ay) * t)
            }
        }
        seg(300f, 360f, 372f, 215f, 16, true)
        seg(372f, 215f, 384f, 252f, 6, false)
        seg(384f, 252f, 376f, 175f, 8, false)
        seg(376f, 175f, 322f, 212f, 8, false)

        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.ARROW, res!!.kind)
        assertNotNull(res.arrowTip)
        assertTrue(res.arrowTip!!.y < 190f)
    }

    @Test
    fun rejectsRightAngleLCornerAsArrow() {
        val pts = mutableListOf<Pt>()
        for (i in 0..20) pts += Pt(100f + i * 12f, 200f)
        for (i in 1..10) pts += Pt(340f, 200f + i * 8f)
        val res = AutoShapeRecognizer.recognize(pts)
        assertTrue(res == null || res.kind != RecognizedKind.ARROW)
    }

    @Test
    fun snapToGridAlignsLineRectCircleAndContinuousPageToExactTemplateLattice() {
        val grid = AutoShapeRecognizer.buildGridSnapSpec(1754, 2480, com.notesalternative.app.model.PageTemplate.MEDIUM_GRID)
        assertNotNull(grid)
        val g = grid!!
        // Verify exact match against TemplateRenderer.computeTemplateGridForPage
        val ref = com.notesalternative.app.model.TemplateRenderer.computeTemplateGridForPage(
            1754,
            2480,
            com.notesalternative.app.model.PageTemplate.MEDIUM_GRID,
        )!!
        assertEquals(ref.left, g.originX, 0.001f)
        assertEquals(ref.top, g.originY, 0.001f)
        assertEquals(ref.step, g.stepX, 0.001f)

        // Line drawn slightly off grid intersections -> snaps cleanly onto exact grid nodes
        val linePts = com.onyx.android.sdk.pen.data.TouchPointList()
        val x1 = g.originX + 2 * g.stepX + 9f
        val y1 = g.originY + 3 * g.stepY - 7f
        val x2 = g.originX + 8 * g.stepX - 11f
        val y2 = g.originY + 3 * g.stepY + 8f
        for (i in 0..20) {
            val t = i / 20f
            linePts.add(com.onyx.android.sdk.data.note.TouchPoint(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, 0.5f, 1f, 1000L + i * 5L))
        }
        val snappedLine = AutoShapeRecognizer.recognizeInteractive(linePts, g)
        assertNotNull(snappedLine)
        assertEquals(RecognizedKind.LINE, snappedLine!!.kind)
        assertEquals(g.originX + 2 * g.stepX, snappedLine.anchorX, 0.01f)
        assertEquals(g.originY + 3 * g.stepY, snappedLine.anchorY, 0.01f)
        assertEquals(g.originX + 8 * g.stepX, snappedLine.endX, 0.01f)
        assertEquals(g.originY + 3 * g.stepY, snappedLine.endY, 0.01f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.HORIZONTAL, snappedLine.snapOrientation)

        // Live drag onto another grid intersection snaps magnetically
        val dragged = AutoShapeRecognizer.updateInteractiveTip(
            snappedLine,
            g.originX + 10 * g.stepX + 12f,
            g.originY + 7 * g.stepY - 10f,
            g,
        )
        assertEquals(g.originX + 10 * g.stepX, dragged.endX, 0.01f)
        assertEquals(g.originY + 7 * g.stepY, dragged.endY, 0.01f)

        // Lined paper snaps Y to ruled lines while keeping X free
        val lined = AutoShapeRecognizer.buildGridSnapSpec(1754, 2480, com.notesalternative.app.model.PageTemplate.LINED)
        assertNotNull(lined)
        assertEquals(0f, lined!!.stepX, 0.001f)
        assertEquals(333.5f, lined.snapX(333.5f), 0.001f)
        val expectedLineY = lined.originY + 4 * lined.stepY
        assertEquals(expectedLineY, lined.snapY(expectedLineY + 11f), 0.01f)

        // Blank paper returns null (no grid snap)
        assertNull(AutoShapeRecognizer.buildGridSnapSpec(1754, 2480, com.notesalternative.app.model.PageTemplate.BLANK))

        // Continuous scroll page 2 snaps to exact page-2 grid row
        val contGrid = AutoShapeRecognizer.buildGridSnapSpec(
            1754,
            2480,
            com.notesalternative.app.model.PageTemplate.GRID,
            repeatPageHeight = 2480f,
        )!!
        val p2RowY = 2480f + contGrid.originY + 5 * contGrid.stepY
        assertEquals(p2RowY, contGrid.snapY(p2RowY + 14f), 0.01f)
    }

    @Test
    fun detectsClosedCircleAxisAlignedAndRotatedEllipseForLassoCenterCrosshair() {
        val circle = (0..72).map { i ->
            val a = 2.0 * PI * i / 72.0
            Pt(400f + 120f * cos(a).toFloat(), 500f + 120f * sin(a).toFloat())
        }
        assertTrue(AutoShapeRecognizer.isClosedOvalPoints(circle))

        val ellipse = (0..72).map { i ->
            val a = 2.0 * PI * i / 72.0
            Pt(500f + 220f * cos(a).toFloat(), 300f + 95f * sin(a).toFloat())
        }
        assertTrue(AutoShapeRecognizer.isClosedOvalPoints(ellipse))

        // 45-degree rotated ellipse (e.g. rotated via Lasso handle)
        val rotRad = Math.toRadians(45.0)
        val cosR = cos(rotRad).toFloat()
        val sinR = sin(rotRad).toFloat()
        val rotatedEllipse = (0..72).map { i ->
            val a = 2.0 * PI * i / 72.0
            val ux = 210f * cos(a).toFloat()
            val uy = 85f * sin(a).toFloat()
            Pt(600f + ux * cosR - uy * sinR, 600f + ux * sinR + uy * cosR)
        }
        assertTrue(AutoShapeRecognizer.isClosedOvalPoints(rotatedEllipse))

        // Rectangles, squares, triangles, and open arcs must NOT trigger oval crosshair
        assertFalse(AutoShapeRecognizer.isClosedOvalPoints(sampleBox(100f, 100f, 340f, 340f)))
        assertFalse(AutoShapeRecognizer.isClosedOvalPoints(sampleBox(100f, 100f, 500f, 280f)))
        assertFalse(
            AutoShapeRecognizer.isClosedOvalPoints(
                sampleTriangleStroke(Pt(300f, 100f), Pt(480f, 400f), Pt(120f, 400f)),
            ),
        )
        val halfArc = (0..30).map { i ->
            val a = PI * i / 30.0
            Pt(400f + 120f * cos(a).toFloat(), 400f + 120f * sin(a).toFloat())
        }
        assertFalse(AutoShapeRecognizer.isClosedOvalPoints(halfArc))
    }

    private fun sampleTriangleStroke(v0: Pt, v1: Pt, v2: Pt): List<Pt> {
        val out = mutableListOf<Pt>()
        fun edge(a: Pt, b: Pt) {
            for (i in 0..16) {
                val f = i / 16f
                val wobble = sin(i.toDouble()).toFloat() * 2.0f
                out += Pt(a.x + (b.x - a.x) * f + wobble, a.y + (b.y - a.y) * f + wobble)
            }
        }
        edge(v0, v1)
        edge(v1, v2)
        edge(v2, v0)
        return out
    }

    private fun sampleBox(l: Float, t: Float, r: Float, b: Float): List<Pt> {
        val out = mutableListOf<Pt>()
        fun edge(x1: Float, y1: Float, x2: Float, y2: Float) {
            for (i in 0..14) {
                val f = i / 14f
                val wobble = sin(i.toDouble()).toFloat() * 2.5f
                out += Pt(x1 + (x2 - x1) * f + wobble, y1 + (y2 - y1) * f + wobble)
            }
        }
        edge(l, t, r, t)
        edge(r, t, r, b)
        edge(r, b, l, b)
        edge(l, b, l, t)
        return out
    }
}
