package com.inkcraft.onyx

import com.inkcraft.onyx.model.AutoShapeRecognizer
import com.inkcraft.onyx.model.AutoShapeRecognizer.Pt
import com.inkcraft.onyx.model.AutoShapeRecognizer.RecognizedKind
import org.junit.Assert.assertEquals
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
