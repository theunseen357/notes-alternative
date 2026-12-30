package com.notesalternative.app

import com.notesalternative.app.model.AutoShapeRecognizer
import com.notesalternative.app.model.AutoShapeRecognizer.Pt
import com.notesalternative.app.model.AutoShapeRecognizer.RecognizedKind
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.data.TouchPointList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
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

    @Test
    fun recognizesHandDrawnSinAndNegativeSinWaves() {
        // 1 full cycle of sin(x) with natural hand wobble + 2-degree tilt + trailing dwell
        val sinPts = mutableListOf<Pt>()
        val baseline = 500f
        val amp = 90f
        val span = 320f
        for (i in 0..72) {
            val t = i / 72f
            val u = t * span
            val wobble = sin(i * 1.9).toFloat() * 4.5f
            val tilt = t * 10f
            // Android Y-down: +sin(x) rises upward first (smaller Y)
            sinPts += Pt(120f + u, baseline - amp * sin(2.0 * PI * t).toFloat() + wobble + tilt)
        }
        repeat(10) { sinPts += Pt(440f, baseline + 10f) }

        val res = AutoShapeRecognizer.recognize(sinPts)
        assertNotNull(res)
        assertEquals(RecognizedKind.SINE_WAVE, res!!.kind)
        assertEquals(0f, res.wavePhaseRad, 0.05f)
        assertEquals(1.0f, res.waveCycles, 0.05f)
        assertEquals(amp, res.waveAmplitude, 15f)
        assertTrue(res.points.size >= 40)
        // First peak should be UP (smaller Y than baseline)
        assertTrue(res.points[res.points.size / 4].y < res.waveBaselineY - 60f)

        // 2.5 cycles of -sin(x) (goes DOWN first)
        val negSinPts = (0..120).map { i ->
            val t = i / 120f
            val u = t * 700f
            Pt(100f + u, 600f + 75f * sin(2.0 * PI * 2.5 * t).toFloat())
        }
        val negRes = AutoShapeRecognizer.recognize(negSinPts)
        assertNotNull(negRes)
        assertEquals(RecognizedKind.SINE_WAVE, negRes!!.kind)
        assertEquals(PI.toFloat(), abs(negRes.wavePhaseRad), 0.05f)
        assertEquals(2.5f, negRes.waveCycles, 0.05f)
    }

    @Test
    fun recognizesCosAndNegativeCosWavesIncludingSingleCycle() {
        // 1 full cycle of cos(x): starts at TOP peak -> bottom trough -> top peak
        val cos1 = (0..80).map { i ->
            val t = i / 80f
            val wobble = sin(i * 2.3).toFloat() * 3.0f
            Pt(150f + t * 340f, 480f - 85f * cos(2.0 * PI * t).toFloat() + wobble)
        }
        val res1 = AutoShapeRecognizer.recognize(cos1)
        assertNotNull(res1)
        assertEquals(RecognizedKind.SINE_WAVE, res1!!.kind)
        assertEquals((PI * 0.5).toFloat(), res1.wavePhaseRad, 0.05f)
        assertEquals(1.0f, res1.waveCycles, 0.05f)
        // Starts at top peak (y < baseline)
        assertTrue(res1.points.first().y < res1.waveBaselineY - 65f)

        // 2 full cycles of -cos(x): starts at BOTTOM trough
        val negCos2 = (0..110).map { i ->
            val t = i / 110f
            Pt(100f + t * 560f, 700f + 80f * cos(2.0 * PI * 2.0 * t).toFloat())
        }
        val res2 = AutoShapeRecognizer.recognize(negCos2)
        assertNotNull(res2)
        assertEquals(RecognizedKind.SINE_WAVE, res2!!.kind)
        assertEquals((-PI * 0.5).toFloat(), res2.wavePhaseRad, 0.05f)
        assertEquals(2.0f, res2.waveCycles, 0.05f)
        // Starts at bottom trough (y > baseline)
        assertTrue(res2.points.first().y > res2.waveBaselineY + 60f)
    }

    @Test
    fun recognizesRightToLeftAndPhaseShiftedWaves() {
        // Drawn right-to-left (x: 680 -> 200)
        val rtlPts = (0..90).map { i ->
            val t = i / 90f
            Pt(680f - t * 480f, 420f - 70f * sin(2.0 * PI * 2.0 * t).toFloat())
        }
        val rtlRes = AutoShapeRecognizer.recognize(rtlPts)
        assertNotNull(rtlRes)
        assertEquals(RecognizedKind.SINE_WAVE, rtlRes!!.kind)
        assertTrue(rtlRes.waveEndX < rtlRes.waveStartX)
        assertEquals(2.0f, rtlRes.waveCycles, 0.05f)

        // Deliberate 45-degree phase shift (outside +/-32 deg canonical snap window)
        val phase45 = Math.toRadians(45.0)
        val shiftedPts = (0..100).map { i ->
            val t = i / 100f
            Pt(100f + t * 520f, 500f - 80f * sin(2.0 * PI * 2.0 * t + phase45).toFloat())
        }
        val shiftedRes = AutoShapeRecognizer.recognize(shiftedPts)
        assertNotNull(shiftedRes)
        assertEquals(RecognizedKind.SINE_WAVE, shiftedRes!!.kind)
        assertEquals(phase45.toFloat(), shiftedRes.wavePhaseRad, 0.12f)
    }

    @Test
    fun rejectsSingleArchParabolaVChevronAndIrregularHandwritingAsWave() {
        // 1. Half-sine arch (0.5 cycle) -> snaps cleanly as ARC (never SINE_WAVE)
        val arch = (0..50).map { i ->
            val t = i / 50f
            Pt(120f + t * 320f, 420f - 110f * sin(PI * t).toFloat())
        }
        val archRes = AutoShapeRecognizer.recognize(arch)
        assertNotNull(archRes)
        assertEquals(RecognizedKind.ARC, archRes!!.kind)

        // 2. Parabola U-bowl -> snaps cleanly as ARC (never SINE_WAVE)
        val parabola = (0..50).map { i ->
            val t = i / 50f
            val u = 2f * t - 1f
            Pt(120f + t * 320f, 300f + 130f * (1f - u * u))
        }
        val parabolaRes = AutoShapeRecognizer.recognize(parabola)
        assertNotNull(parabolaRes)
        assertEquals(RecognizedKind.ARC, parabolaRes!!.kind)

        // 3. Sharp V chevron -> must NOT snap to cosine
        val vShape = mutableListOf<Pt>()
        for (i in 0..25) vShape += Pt(120f + i * 6f, 260f + i * 6f)
        for (i in 1..25) vShape += Pt(270f + i * 6f, 410f - i * 6f)
        assertNull(AutoShapeRecognizer.recognize(vShape))

        // 4. Irregular jagged handwriting scribble (uneven peaks & spacing) -> must return null
        val jagged = listOf(
            Pt(100f, 400f), Pt(125f, 310f), Pt(148f, 420f), Pt(190f, 370f),
            Pt(210f, 455f), Pt(235f, 290f), Pt(295f, 395f), Pt(320f, 355f),
            Pt(375f, 460f), Pt(420f, 340f), Pt(460f, 410f), Pt(510f, 380f),
        )
        val denseJagged = mutableListOf<Pt>()
        for (i in 0 until jagged.lastIndex) {
            val a = jagged[i]
            val b = jagged[i + 1]
            for (s in 0..4) {
                val f = s / 5f
                denseJagged += Pt(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
            }
        }
        denseJagged += jagged.last()
        assertNull(AutoShapeRecognizer.recognize(denseJagged))

        // 5. Cursive looping handwriting (backtracks horizontally) -> must return null
        val cursiveLoops = (0..90).map { i ->
            val a = i * 0.28
            Pt(120f + i * 4.5f - 36f * cos(a).toFloat(), 400f - 65f * sin(a).toFloat())
        }
        assertNull(AutoShapeRecognizer.recognize(cursiveLoops))
    }

    @Test
    fun interactiveWaveSupportsGridSnapHorizontalCycleExtensionAndVerticalAmplitudeDrag() {
        val grid = AutoShapeRecognizer.buildGridSnapSpec(
            1754,
            2480,
            com.notesalternative.app.model.PageTemplate.MEDIUM_GRID,
        )!!
        val startX = grid.originX + 2f * grid.stepX + 8f
        val baselineY = grid.originY + 8f * grid.stepY - 6f
        val period = grid.stepX * 4f + 7f
        val amp = grid.stepY * 2f + 5f

        val tpl = com.onyx.android.sdk.pen.data.TouchPointList()
        for (i in 0..72) {
            val t = i / 72f
            val x = startX + t * period
            val y = baselineY - amp * sin(2.0 * PI * t).toFloat()
            tpl.add(com.onyx.android.sdk.data.note.TouchPoint(x, y, 0.5f, 1.0f, 1000L + i * 5L))
        }

        val live = AutoShapeRecognizer.recognizeInteractive(tpl, grid)
        assertNotNull(live)
        assertEquals(RecognizedKind.SINE_WAVE, live!!.kind)
        // Baseline, startX, amplitude, and wavelength snap cleanly to MEDIUM_GRID
        assertEquals(grid.originX + 2f * grid.stepX, live.anchorX, 0.01f)
        assertEquals(grid.originY + 8f * grid.stepY, live.anchorY, 0.01f)
        assertEquals(grid.stepY * 2f, live.ry, 0.01f)
        assertEquals(grid.stepX * 4f, live.rx, 0.01f)
        assertEquals(1.0f, live.waveCycles, 0.01f)

        // Drag right by 1 extra wavelength with small +/-12px vertical hand drift:
        // must extend to 2.0 cycles while keeping amplitude rock-steady!
        val extended = AutoShapeRecognizer.updateInteractiveTip(
            live,
            live.anchorX + live.rx * 2.0f + 5f,
            live.waveInitialTipY + 12f,
            grid,
        )
        assertEquals(2.0f, extended.waveCycles, 0.01f)
        assertEquals(live.ry, extended.ry, 0.01f)

        // Drag clearly upward outside the 28px deadzone -> grows amplitude by grid row steps
        val taller = AutoShapeRecognizer.updateInteractiveTip(
            live,
            live.anchorX + live.rx * 2.0f,
            live.waveInitialTipY - 28f - grid.stepY,
            grid,
        )
        assertEquals(grid.stepY * 3f, taller.ry, 0.01f)

        val built = AutoShapeRecognizer.buildTouchPoints(taller)
        assertTrue(built.size() >= 60)

        // Confirm clean 1-cycle & 2-cycle sine waves do NOT trigger Scribble-to-Erase
        val wave2D = (0..80).map { i ->
            val t = i / 80f
            com.notesalternative.app.model.ScribbleToEraseDetector.Point2D(
                100f + t * 520f,
                400f - 80f * sin(2.0 * PI * 2.0 * t).toFloat(),
            )
        }
        assertFalse(com.notesalternative.app.model.ScribbleToEraseDetector.isScribbleGesture(wave2D))
    }

    @Test
    fun arrowsEmitSolidFilledTriangularArrowheads() {
        val pts = mutableListOf<Pt>()
        for (i in 0..24) pts += Pt(100f + i * 14f, 300f)
        for (i in 1..8) pts += Pt(436f - i * 6f, 300f - i * 4f)
        val res = AutoShapeRecognizer.recognize(pts)
        assertNotNull(res)
        assertEquals(RecognizedKind.ARROW, res!!.kind)
        val tip = res.arrowTip!!
        val head = AutoShapeRecognizer.computeArrowHead(100f, 300f, tip.x, tip.y)
        // Must end right at apex and contain dense interior fill points inside the triangle head
        assertEquals(tip.x, res.points.last().x, 0.5f)
        assertEquals(tip.y, res.points.last().y, 0.5f)
        val insideHead = res.points.count { p ->
            p.x > head.baseCenter.x && p.x < tip.x && abs(p.y - tip.y) < abs(head.leftWing.y - tip.y)
        }
        assertTrue("Expected solid scanline fill inside arrowhead, got $insideHead pts", insideHead >= 30)
    }

    @Test
    fun recognizesParabolaCircularArcExponentialCurveAndSupportsInteractiveDrag() {
        // 1. Symmetric inverted parabola with slight hand wobble
        val paraPts = (0..54).map { i ->
            val t = i / 54f
            val u = 2f * t - 1f
            val wobble = sin(i * 1.7).toFloat() * 2.5f
            Pt(140f + t * 340f, 460f - 140f * (1f - u * u) + wobble)
        }
        val paraRes = AutoShapeRecognizer.recognize(paraPts)
        assertNotNull(paraRes)
        assertEquals(RecognizedKind.ARC, paraRes!!.kind)
        assertNotNull(paraRes.arcControlPt)
        // Endpoints snapped flat horizontally and control point snapped symmetrically to center X
        assertEquals(paraRes.points.first().y, paraRes.points.last().y, 0.05f)
        assertEquals((paraRes.points.first().x + paraRes.points.last().x) * 0.5f, paraRes.arcControlPt!!.x, 1.0f)

        // 2. Exponential charging curve (1 - e^-t): smooth asymmetric curve
        val expPts = (0..50).map { i ->
            val t = i / 50f
            val yNorm = (1.0 - kotlin.math.exp(-3.5 * t)).toFloat()
            Pt(120f + t * 340f, 520f - yNorm * 220f)
        }
        val expRes = AutoShapeRecognizer.recognize(expPts)
        assertNotNull(expRes)
        assertEquals(RecognizedKind.ARC, expRes!!.kind)

        // 2b. Deep tall U-shape (1.4:1 depth-to-width) & inverted tall arch (∩) with steep sides
        val deepU = (0..60).map { i ->
            val t = i / 60f
            val u = 2f * t - 1f
            // Slight inward tilt near top tips (real hand-drawn deep U)
            val x = 200f + t * 180f - 12f * u * (1f - u * u)
            val y = 200f + 260f * (1f - u * u)
            Pt(x, y)
        }
        val deepURes = AutoShapeRecognizer.recognize(deepU)
        assertNotNull(deepURes)
        assertEquals(RecognizedKind.ARC, deepURes!!.kind)

        val deepInvertedU = (0..60).map { i ->
            val t = i / 60f
            val u = 2f * t - 1f
            Pt(200f + t * 180f, 480f - 260f * (1f - u * u))
        }
        val deepInvRes = AutoShapeRecognizer.recognize(deepInvertedU)
        assertNotNull(deepInvRes)
        assertEquals(RecognizedKind.ARC, deepInvRes!!.kind)
        // Must also survive detectEditableCurve so Lasso shows its Bend Handle
        assertNotNull(AutoShapeRecognizer.detectEditableCurve(deepInvRes.points))

        // 3. Interactive drag scales/rotates the arc smoothly
        val tpl = com.onyx.android.sdk.pen.data.TouchPointList()
        paraPts.forEachIndexed { idx, p ->
            tpl.add(com.onyx.android.sdk.data.note.TouchPoint(p.x, p.y, 0.5f, 1.0f, 1000L + idx * 5L))
        }
        val live = AutoShapeRecognizer.recognizeInteractive(tpl)
        assertNotNull(live)
        assertEquals(RecognizedKind.ARC, live!!.kind)
        val stretched = AutoShapeRecognizer.updateInteractiveTip(live, live.anchorX + 520f, live.anchorY + 4f)
        assertEquals(AutoShapeRecognizer.SnapOrientation.HORIZONTAL, stretched.snapOrientation)
        assertEquals(live.anchorY, stretched.endY, 0.01f)
        val built = AutoShapeRecognizer.buildTouchPoints(stretched)
        assertTrue(built.size() >= 30)
    }

    @Test
    fun recognizesGentleSingleBarbAndDeepVHeadCurvedArrowsWithFilledHead() {
        fun sampleQuad(p0: Pt, pc: Pt, p1: Pt, steps: Int): List<Pt> = (0..steps).map { i ->
            val t = i / steps.toFloat()
            val omt = 1f - t
            Pt(
                omt * omt * p0.x + 2f * omt * t * pc.x + t * t * p1.x,
                omt * omt * p0.y + 2f * omt * t * pc.y + t * t * p1.y,
            )
        }

        // 1. Gentle curved arrow (bow = 50 px over 300 px) with single backward barb
        val p0 = Pt(120f, 400f)
        val pc = Pt(270f, 300f) // bow height = 50 px upward
        val p1 = Pt(420f, 400f)
        val gentlePts = sampleQuad(p0, pc, p1, 44).toMutableList()
        // Arriving tangent at p1 is along (p1 - pc) = (150, +100) -> unit (0.832, 0.555)
        // Single backward barb flaring above the curve
        for (i in 1..8) {
            val f = i / 8f
            gentlePts += Pt(p1.x - f * 42f, p1.y - f * 6f)
        }
        val gentleRes = AutoShapeRecognizer.recognize(gentlePts)
        assertNotNull(gentleRes)
        assertEquals(RecognizedKind.CURVED_ARROW, gentleRes!!.kind)
        assertNotNull(gentleRes.arrowTip)
        assertNotNull(gentleRes.arcControlPt)

        // 2. Deep curved arrow (bow = 110 px) with bilateral V arrowhead + interactive drag
        val dp0 = Pt(140f, 520f)
        val dpc = Pt(300f, 300f)
        val dp1 = Pt(460f, 520f)
        val deepPts = sampleQuad(dp0, dpc, dp1, 48).toMutableList()
        // Arriving tangent (160, +220) -> unit (0.588, 0.809)
        for (i in 1..6) deepPts += Pt(dp1.x - i * 8f, dp1.y - i * 4f)
        for (i in 1..6) deepPts += Pt(dp1.x - 48f + i * 8f, dp1.y - 24f + i * 4f)
        for (i in 1..6) deepPts += Pt(dp1.x - i * 1.5f, dp1.y - i * 9f)

        val deepRes = AutoShapeRecognizer.recognize(deepPts)
        assertNotNull(deepRes)
        assertEquals(RecognizedKind.CURVED_ARROW, deepRes!!.kind)
        assertTrue(deepRes.points.size >= 80)

        val tpl = com.onyx.android.sdk.pen.data.TouchPointList()
        deepPts.forEachIndexed { idx, p ->
            tpl.add(com.onyx.android.sdk.data.note.TouchPoint(p.x, p.y, 0.5f, 1.0f, 1000L + idx * 5L))
        }
        val live = AutoShapeRecognizer.recognizeInteractive(tpl)
        assertNotNull(live)
        assertEquals(RecognizedKind.CURVED_ARROW, live!!.kind)
        val dragged = AutoShapeRecognizer.updateInteractiveTip(live, live.anchorX + 420f, live.anchorY - 120f)
        val built = AutoShapeRecognizer.buildTouchPoints(dragged)
        assertTrue(built.size() >= 80)
    }

    @Test
    fun recognizesFirstQuadrantCoordinateAxesBothDirectionsWithGridSnapAndLiveDrag() {
        // 1. Classic L drawn top-down along Y then right along X (with slight hand angle error)
        val lDownRight = mutableListOf<Pt>()
        for (i in 0..24) {
            val t = i / 24f
            lDownRight += Pt(200f + t * 8f, 180f + t * 280f) // slight tilt down to (208, 460)
        }
        for (i in 1..30) {
            val t = i / 30f
            lDownRight += Pt(208f + t * 360f, 460f - t * 10f) // slight tilt right to (568, 450)
        }
        val res1 = AutoShapeRecognizer.recognize(lDownRight)
        assertNotNull(res1)
        assertEquals(RecognizedKind.COORDINATE_AXES, res1!!.kind)
        assertNotNull(res1.axesOrigin)
        assertFalse(res1.axesEndedOnY)
        assertTrue(res1.axesXLen >= 320f)
        assertTrue(res1.axesYLen >= 240f)
        // Starts at +Y tip and ends at +X tip with filled heads at both tips, AND extends into all 4 quadrants (+)
        val origin1 = res1.axesOrigin!!
        assertEquals(origin1.x, res1.points.first().x, 0.5f)
        assertEquals(origin1.y - res1.axesYLen, res1.points.first().y, 0.5f)
        assertEquals(origin1.x + res1.axesXLen, res1.points.last().x, 0.5f)
        assertEquals(origin1.y, res1.points.last().y, 0.5f)
        // Verify negative X (left of origin, clamped cleanly inside left margin) and negative Y (below origin) arms
        val minAxisX = res1.points.minOf { it.x }
        val maxAxisY = res1.points.maxOf { it.y }
        assertTrue("Expected -X arm left of origin, minX=$minAxisX originX=${origin1.x}", minAxisX < origin1.x - 100f)
        assertTrue("Expected -X arm clamped safely inside left page margin, minX=$minAxisX", minAxisX >= 23f)
        assertEquals(origin1.y + res1.axesYLen, maxAxisY, 1.0f)

        // Centered L in middle of page produces symmetric 4-quadrant (+) arms
        val centeredL = (0..20).map { i -> Pt(600f, 500f + i * 10f) } +
            (1..20).map { i -> Pt(600f + i * 12f, 700f) }
        val resCentered = AutoShapeRecognizer.recognize(centeredL)
        assertNotNull(resCentered)
        assertEquals(RecognizedKind.COORDINATE_AXES, resCentered!!.kind)
        val cOrigin = resCentered.axesOrigin!!
        assertEquals(cOrigin.x - resCentered.axesXLen, resCentered.points.minOf { it.x }, 1.0f)
        assertEquals(cOrigin.x + resCentered.axesXLen, resCentered.points.maxOf { it.x }, 1.0f)
        assertEquals(cOrigin.y - resCentered.axesYLen, resCentered.points.minOf { it.y }, 1.0f)
        assertEquals(cOrigin.y + resCentered.axesYLen, resCentered.points.maxOf { it.y }, 1.0f)

        // 2. Reverse L drawn right-to-left along X then up along Y
        val lLeftUp = mutableListOf<Pt>()
        for (i in 0..28) {
            val t = i / 28f
            lLeftUp += Pt(560f - t * 340f, 480f)
        }
        for (i in 1..24) {
            val t = i / 24f
            lLeftUp += Pt(220f, 480f - t * 260f)
        }
        val res2 = AutoShapeRecognizer.recognize(lLeftUp)
        assertNotNull(res2)
        assertEquals(RecognizedKind.COORDINATE_AXES, res2!!.kind)
        assertTrue(res2.axesEndedOnY)

        // 3. Inverted top-right corner (-> then down) must NOT trigger COORDINATE_AXES or ARROW
        val topRightCorner = mutableListOf<Pt>()
        for (i in 0..20) topRightCorner += Pt(120f + i * 12f, 200f)
        for (i in 1..20) topRightCorner += Pt(360f, 200f + i * 10f)
        assertNull(AutoShapeRecognizer.recognize(topRightCorner))

        // 4. Interactive Grid Snap & live drag (X extends horizontally; Y grows when pulling up)
        val grid = AutoShapeRecognizer.buildGridSnapSpec(
            1754,
            2480,
            com.notesalternative.app.model.PageTemplate.MEDIUM_GRID,
        )!!
        val tpl = com.onyx.android.sdk.pen.data.TouchPointList()
        val oxRaw = grid.originX + 3f * grid.stepX + 7f
        val oyRaw = grid.originY + 12f * grid.stepY - 6f
        for (i in 0..20) {
            val t = i / 20f
            tpl.add(com.onyx.android.sdk.data.note.TouchPoint(oxRaw, oyRaw - (1f - t) * grid.stepY * 5f, 0.5f, 1f, 1000L + i * 5L))
        }
        for (i in 1..25) {
            val t = i / 25f
            tpl.add(com.onyx.android.sdk.data.note.TouchPoint(oxRaw + t * grid.stepX * 7f, oyRaw, 0.5f, 1f, 1200L + i * 5L))
        }
        val live = AutoShapeRecognizer.recognizeInteractive(tpl, grid)
        assertNotNull(live)
        assertEquals(RecognizedKind.COORDINATE_AXES, live!!.kind)
        assertEquals(grid.originX + 3f * grid.stepX, live.anchorX, 0.01f)
        assertEquals(grid.originY + 12f * grid.stepY, live.anchorY, 0.01f)

        // Drag horizontally further right with small vertical drift inside deadzone: X grows, Y stays steady
        val wider = AutoShapeRecognizer.updateInteractiveTip(
            live,
            live.anchorX + grid.stepX * 10f + 5f,
            live.anchorY - 10f,
            grid,
        )
        assertEquals(grid.stepX * 10f, wider.rx, 0.01f)
        assertEquals(live.ry, wider.ry, 0.01f)

        // Drag clearly upward outside deadzone: Y axis grows snapped to grid
        val taller = AutoShapeRecognizer.updateInteractiveTip(
            live,
            live.anchorX + grid.stepX * 10f,
            live.anchorY - 24f - grid.stepY * 2f,
            grid,
        )
        assertEquals(live.ry + grid.stepY * 2f, taller.ry, 0.01f)
        val built = AutoShapeRecognizer.buildTouchPoints(taller)
        assertTrue(built.size() >= 100)
    }

    @Test
    fun detectsSineAndCosineWaveMidlineGuideForLassoIncludingMultiCycleAndRotated() {
        // 1. 1-cycle sin(x)
        val sin1 = (0..80).map { i ->
            val t = i / 80f
            Pt(120f + t * 360f, 520f - 85f * sin(2.0 * PI * t).toFloat())
        }
        val gSin = AutoShapeRecognizer.detectWaveAxisGuide(sin1)
        assertNotNull(gSin)
        assertEquals(120f, gSin!!.start.x, 1.0f)
        assertEquals(480f, gSin.end.x, 1.0f)
        assertEquals(520f, gSin.start.y, 1.5f)
        assertEquals(520f, gSin.end.y, 1.5f)
        assertEquals(300f, gSin.center.x, 1.0f)
        assertEquals(520f, gSin.center.y, 1.5f)

        // 2. 1-cycle cos(x)
        val cos1 = (0..80).map { i ->
            val t = i / 80f
            Pt(150f + t * 340f, 440f - 75f * cos(2.0 * PI * t).toFloat())
        }
        val gCos = AutoShapeRecognizer.detectWaveAxisGuide(cos1)
        assertNotNull(gCos)
        assertEquals(440f, gCos!!.center.y, 2.0f)

        // 3. Long 6-cycle live-extended wave (beyond 4.5 freehand cap)
        val sin6 = (0..240).map { i ->
            val t = i / 240f
            Pt(80f + t * 960f, 600f - 60f * sin(2.0 * PI * 6.0 * t).toFloat())
        }
        val gSin6 = AutoShapeRecognizer.detectWaveAxisGuide(sin6)
        assertNotNull(gSin6)
        assertEquals(600f, gSin6!!.center.y, 2.0f)

        // 4. 30-degree rotated sine wave (e.g. rotated via Lasso)
        val rad = Math.toRadians(30.0)
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val rotWave = (0..100).map { i ->
            val t = i / 100f
            val u = (t - 0.5f) * 440f
            val v = -70f * sin(2.0 * PI * 2.0 * t).toFloat()
            Pt(500f + u * cosR - v * sinR, 500f + u * sinR + v * cosR)
        }
        val gRot = AutoShapeRecognizer.detectWaveAxisGuide(rotWave)
        assertNotNull(gRot)
        assertEquals(500f, gRot!!.center.x, 4.0f)
        assertEquals(500f, gRot.center.y, 4.0f)

        // 5. Non-waves (parabola, half-arch, straight line, box, circle) must return null
        val parabola = (0..50).map { i ->
            val t = i / 50f
            val u = 2f * t - 1f
            Pt(120f + t * 320f, 300f + 130f * (1f - u * u))
        }
        assertNull(AutoShapeRecognizer.detectWaveAxisGuide(parabola))
        val line = (0..40).map { i -> Pt(100f + i * 10f, 300f) }
        assertNull(AutoShapeRecognizer.detectWaveAxisGuide(line))
        assertNull(AutoShapeRecognizer.detectWaveAxisGuide(sampleBox(100f, 100f, 400f, 300f)))
        val circle = (0..72).map { i ->
            val a = 2.0 * PI * i / 72.0
            Pt(400f + 120f * cos(a).toFloat(), 500f + 120f * sin(a).toFloat())
        }
        assertNull(AutoShapeRecognizer.detectWaveAxisGuide(circle))
    }

    @Test
    fun detectsEditableArcAndCurvedArrowAndRebendsCurvatureThroughExactApex() {
        // 1. Committed smooth ARC -> detectEditableCurve recovers exact P0, Pc, P1, apex
        val p0 = Pt(120f, 480f)
        val pc = Pt(300f, 240f)
        val p1 = Pt(480f, 480f)
        val arcPts = AutoShapeRecognizer.sampleQuadBezier(p0, pc, p1)
        val detectedArc = AutoShapeRecognizer.detectEditableCurve(arcPts)
        assertNotNull(detectedArc)
        assertFalse(detectedArc!!.hasArrowHead)
        assertEquals(p0.x, detectedArc.p0.x, 0.5f)
        assertEquals(p0.y, detectedArc.p0.y, 0.5f)
        assertEquals(p1.x, detectedArc.p1.x, 0.5f)
        assertEquals(p1.y, detectedArc.p1.y, 0.5f)
        assertEquals(300f, detectedArc.apex.x, 1.5f)
        assertEquals(360f, detectedArc.apex.y, 1.5f)

        // Rebend apex downward (flipping convex arch into concave U) -> B(0.5) passes through exact apex
        val flippedApex = Pt(340f, 620f)
        val flippedPc = AutoShapeRecognizer.computeControlPointForApex(detectedArc.p0, detectedArc.p1, flippedApex)
        val rebentArc = AutoShapeRecognizer.EditableCurve(detectedArc.p0, flippedPc, detectedArc.p1, hasArrowHead = false)
        assertEquals(flippedApex.x, rebentArc.apex.x, 0.01f)
        assertEquals(flippedApex.y, rebentArc.apex.y, 0.01f)
        val rebentArcTpl = AutoShapeRecognizer.buildCurvedTouchPoints(
            rebentArc.p0,
            rebentArc.pc,
            rebentArc.p1,
            hasArrowHead = false,
            medianPressure = 0.5f,
            baseSize = 1.0f,
            baseTimestamp = 1000L,
        )
        assertTrue(rebentArcTpl.size() >= 40)

        // 2. Committed CURVED_ARROW (with solid filled head) -> recovers Pc & hasArrowHead == true
        val caPts = AutoShapeRecognizer.sampleCurvedArrow(p0, pc, p1)
        val detectedArrow = AutoShapeRecognizer.detectEditableCurve(caPts)
        assertNotNull(detectedArrow)
        assertTrue(detectedArrow!!.hasArrowHead)
        assertEquals(p0.x, detectedArrow.p0.x, 0.5f)
        assertEquals(p1.x, detectedArrow.p1.x, 0.5f)
        assertEquals(300f, detectedArrow.apex.x, 4.0f)
        assertEquals(360f, detectedArrow.apex.y, 4.0f)

        // Flatten curved arrow completely straight (apex right on chord midpoint) -> still builds valid filled arrow
        val flatApex = Pt(300f, 480f)
        val flatPc = AutoShapeRecognizer.computeControlPointForApex(p0, p1, flatApex)
        val flatArrowTpl = AutoShapeRecognizer.buildCurvedTouchPoints(
            p0,
            flatPc,
            p1,
            hasArrowHead = true,
            medianPressure = 0.5f,
            baseSize = 1.0f,
            baseTimestamp = 2000L,
        )
        assertTrue(flatArrowTpl.size() >= 80)
        assertEquals(p1.x, flatArrowTpl.points.last().x, 0.5f)
        assertEquals(p1.y, flatArrowTpl.points.last().y, 0.5f)

        // 3. Non-curves must NOT show Bend Handle (straight line, straight arrow, L-axes, sine wave, box, circle)
        assertNull(AutoShapeRecognizer.detectEditableCurve((0..40).map { i -> Pt(100f + i * 10f, 300f) }))
        val straightArrow = AutoShapeRecognizer.recognize(
            (0..24).map { i -> Pt(100f + i * 12f, 300f) } + (1..8).map { i -> Pt(388f - i * 6f, 300f - i * 4f) },
        )!!.points
        assertNull(AutoShapeRecognizer.detectEditableCurve(straightArrow))
        val lAxes = AutoShapeRecognizer.recognize(
            (0..20).map { i -> Pt(200f, 180f + i * 14f) } + (1..24).map { i -> Pt(200f + i * 14f, 460f) },
        )!!.points
        assertNull(AutoShapeRecognizer.detectEditableCurve(lAxes))
        val sinWave = (0..80).map { i ->
            val t = i / 80f
            Pt(100f + t * 360f, 400f - 80f * sin(2.0 * PI * t).toFloat())
        }
        assertNull(AutoShapeRecognizer.detectEditableCurve(sinWave))
        assertNull(AutoShapeRecognizer.detectEditableCurve(sampleBox(100f, 100f, 400f, 300f)))
        val closedCircle = (0..72).map { i ->
            val a = 2.0 * PI * i / 72.0
            Pt(400f + 120f * cos(a).toFloat(), 500f + 120f * sin(a).toFloat())
        }
        assertNull(AutoShapeRecognizer.detectEditableCurve(closedCircle))
    }

    @Test
    fun arrowHeadsStayConstantSizeAcrossShortMediumAndLongArrows() {
        val expectedLen = AutoShapeRecognizer.FIXED_ARROW_HEAD_LEN_PX
        val expectedWingSpan = expectedLen * 0.42f * 2f

        for (shaftLen in listOf(120f, 350f, 950f)) {
            val head = AutoShapeRecognizer.computeArrowHead(100f, 300f, 100f + shaftLen, 300f)
            val headLen = hypot(head.tip.x - head.baseCenter.x, head.tip.y - head.baseCenter.y)
            val wingSpan = hypot(head.leftWing.x - head.rightWing.x, head.leftWing.y - head.rightWing.y)
            assertEquals("Head length must stay fixed for shaft=$shaftLen", expectedLen, headLen, 0.05f)
            assertEquals("Wing span must stay fixed for shaft=$shaftLen", expectedWingSpan, wingSpan, 0.05f)
        }

        // Tiny stub (< 85 px) still caps head safely so it never exceeds the shaft
        val tinyHead = AutoShapeRecognizer.computeArrowHead(100f, 300f, 150f, 300f)
        val tinyLen = hypot(tinyHead.tip.x - tinyHead.baseCenter.x, tinyHead.tip.y - tinyHead.baseCenter.y)
        assertEquals(17.5f, tinyLen, 0.1f)

        // Coordinate axes heads stay fixed across small, asymmetric, and huge sizes
        for ((rx, ry) in listOf(100f to 100f, 600f to 120f, 900f to 800f)) {
            val state = AutoShapeRecognizer.InteractiveShapeState(
                kind = RecognizedKind.COORDINATE_AXES,
                anchorX = 500f,
                anchorY = 600f,
                endX = 500f + rx,
                endY = 600f - ry,
                rx = rx,
                ry = ry,
                baseRx = rx,
                baseRy = ry,
                initialTipDist = hypot(rx, ry),
                snapOrientation = AutoShapeRecognizer.SnapOrientation.NONE,
                medianPressure = 0.5f,
                baseSize = 1.0f,
                baseTimestamp = 1000L,
                axesNegXLen = rx,
                axesNegYLen = ry,
            )
            val (yHead, xHead) = AutoShapeRecognizer.computeCoordinateAxesHeads(state)
            assertEquals(expectedLen, hypot(yHead.tip.x - yHead.baseCenter.x, yHead.tip.y - yHead.baseCenter.y), 0.05f)
            assertEquals(expectedLen, hypot(xHead.tip.x - xHead.baseCenter.x, xHead.tip.y - xHead.baseCenter.y), 0.05f)
        }
    }

    @Test
    fun lassoResizeAndStretchPreservesFixedArrowHeadOnStraightAndCurvedArrows() {
        fun toTouchPoints(pts: List<Pt>): TouchPointList {
            val out = TouchPointList()
            pts.forEachIndexed { idx, p ->
                out.add(TouchPoint(p.x, p.y, 0.5f, 1.0f, 1000L + idx * 4L))
            }
            return out
        }

        fun measureTipHeadBounds(pts: List<Pt>, tip: Pt, dirX: Float, dirY: Float): Pair<Float, Float> {
            val norm = hypot(dirX, dirY)
            val ux = dirX / norm
            val uy = dirY / norm
            val nx = -uy
            val ny = ux
            // Measure points in the tail arrowhead cluster (last 35% of stroke near tip)
            var maxBack = 0f
            var minSide = Float.MAX_VALUE
            var maxSide = -Float.MAX_VALUE
            for (p in pts) {
                val vx = p.x - tip.x
                val vy = p.y - tip.y
                val back = -(vx * ux + vy * uy)
                val side = vx * nx + vy * ny
                if (back in -1f..42f && abs(side) >= 3f) {
                    if (back > maxBack) maxBack = back
                    if (side < minSide) minSide = side
                    if (side > maxSide) maxSide = side
                }
            }
            return maxBack to (maxSide - minSide)
        }

        // 1. Straight arrow stretched 3.0x horizontally & 0.5x vertically -> fixed 30 px head, zero distortion
        val straightArrow = AutoShapeRecognizer.recognize(
            (0..24).map { i -> Pt(100f + i * 12f, 300f) } + (1..8).map { i -> Pt(388f - i * 6f, 300f - i * 4f) },
        )!!.points
        val detectedStraight = AutoShapeRecognizer.detectEditableStraightArrow(straightArrow)
        assertNotNull(detectedStraight)
        val stretchedStraightTpl = AutoShapeRecognizer.transformArrowOrAxesPreservingHeadSize(
            toTouchPoints(straightArrow),
        ) { x, y -> (100f + (x - 100f) * 3.0f) to (300f + (y - 300f) * 0.5f) }
        assertNotNull(stretchedStraightTpl)
        val stretchedStraightPts = stretchedStraightTpl!!.points.map { Pt(it.x, it.y) }
        assertEquals(detectedStraight!!.tail.x, stretchedStraightPts.first().x, 1.0f)
        val expectedTipX = 100f + (detectedStraight.tip.x - 100f) * 3.0f
        assertEquals(expectedTipX, stretchedStraightPts.last().x, 1.0f)
        val (sHeadLen, sHeadWidth) = measureTipHeadBounds(stretchedStraightPts, stretchedStraightPts.last(), 1f, 0f)
        assertEquals("Stretched straight arrow head length must stay ~30 px (not 90 px)", 30f, sHeadLen, 2.0f)
        assertEquals("Stretched straight arrow head width must stay ~25.2 px (not 12.6 px)", 25.2f, sHeadWidth, 2.0f)

        // Repeated 2nd resize (shrink 0.4x) on the already-stretched arrow still detects & keeps 30 px head
        val shrunkStraightTpl = AutoShapeRecognizer.transformArrowOrAxesPreservingHeadSize(
            stretchedStraightTpl,
        ) { x, y -> (100f + (x - 100f) * 0.4f) to (300f + (y - 300f) * 0.4f) }
        assertNotNull(shrunkStraightTpl)
        val shrunkStraightPts = shrunkStraightTpl!!.points.map { Pt(it.x, it.y) }
        val (s2Len, s2Width) = measureTipHeadBounds(shrunkStraightPts, shrunkStraightPts.last(), 1f, 0f)
        assertEquals(30f, s2Len, 2.0f)
        assertEquals(25.2f, s2Width, 2.0f)

        // 2. Curved arrow stretched 2.5x horizontally & 0.6x vertically -> fixed 30 px tangent head
        val p0 = Pt(120f, 480f)
        val pc = Pt(300f, 240f)
        val p1 = Pt(480f, 480f)
        val curvedTpl = toTouchPoints(AutoShapeRecognizer.sampleCurvedArrow(p0, pc, p1))
        val stretchedCurvedTpl = AutoShapeRecognizer.transformArrowOrAxesPreservingHeadSize(
            curvedTpl,
        ) { x, y -> (120f + (x - 120f) * 2.5f) to (480f + (y - 480f) * 0.6f) }
        assertNotNull(stretchedCurvedTpl)
        val stretchedCurvedPts = stretchedCurvedTpl!!.points.map { Pt(it.x, it.y) }
        val newP1 = Pt(120f + (p1.x - 120f) * 2.5f, 480f + (p1.y - 480f) * 0.6f)
        val newPc = Pt(120f + (pc.x - 120f) * 2.5f, 480f + (pc.y - 480f) * 0.6f)
        assertEquals(p0.x, stretchedCurvedPts.first().x, 1.0f)
        assertEquals(newP1.x, stretchedCurvedPts.last().x, 1.0f)
        assertEquals(newP1.y, stretchedCurvedPts.last().y, 1.0f)
        val (cLen, cWidth) = measureTipHeadBounds(
            stretchedCurvedPts,
            stretchedCurvedPts.last(),
            newP1.x - newPc.x,
            newP1.y - newPc.y,
        )
        assertEquals("Stretched curved arrow head length must stay ~30 px", 30f, cLen, 2.5f)
        assertEquals("Stretched curved arrow head width must stay ~25.2 px", 25.2f, cWidth, 2.5f)

        // Repeated 2nd resize on stretched curved arrow also succeeds
        assertNotNull(
            AutoShapeRecognizer.transformArrowOrAxesPreservingHeadSize(stretchedCurvedTpl) { x, y ->
                (x * 0.8f) to (y * 1.2f)
            },
        )

        // 3. Tight U-turn curved arrow (short chord 70 px, long arc) still detected & preserves 30 px head
        val uCurvePts = AutoShapeRecognizer.sampleCurvedArrow(Pt(150f, 420f), Pt(185f, 120f), Pt(220f, 420f))
        assertTrue(AutoShapeRecognizer.detectEditableArrowOrAxes(uCurvePts) is AutoShapeRecognizer.EditableArrowOrAxes.CurvedArrow)
    }

    @Test
    fun lassoResizeAndStretchPreservesFixedArrowHeadsOnCoordinateAxes() {
        fun toTouchPoints(pts: List<Pt>): TouchPointList {
            val out = TouchPointList()
            pts.forEachIndexed { idx, p ->
                out.add(TouchPoint(p.x, p.y, 0.5f, 1.0f, 1000L + idx * 4L))
            }
            return out
        }

        fun measureHeadAlongDir(pts: List<Pt>, tip: Pt, dirX: Float, dirY: Float): Pair<Float, Float> {
            val norm = hypot(dirX, dirY)
            val ux = dirX / norm
            val uy = dirY / norm
            val nx = -uy
            val ny = ux
            var maxBack = 0f
            var minSide = Float.MAX_VALUE
            var maxSide = -Float.MAX_VALUE
            for (p in pts) {
                val vx = p.x - tip.x
                val vy = p.y - tip.y
                val back = -(vx * ux + vy * uy)
                val side = vx * nx + vy * ny
                if (back in -1f..45f && abs(side) in 3f..30f) {
                    if (back > maxBack) maxBack = back
                    if (side < minSide) minSide = side
                    if (side > maxSide) maxSide = side
                }
            }
            return maxBack to (maxSide - minSide)
        }

        // 1. Standard (+) coordinate axes stretched 2.8x horizontally & 0.55x vertically
        val origin = Pt(400f, 500f)
        val plusAxes = AutoShapeRecognizer.sampleCoordinateAxesFromEndpoints(
            origin = origin,
            yPosTip = Pt(400f, 300f),
            yNegEnd = Pt(400f, 700f),
            xPosTip = Pt(600f, 500f),
            xNegEnd = Pt(200f, 500f),
        )
        val detectedPlus = AutoShapeRecognizer.detectEditableCoordinateAxes(plusAxes)
        assertNotNull(detectedPlus)
        assertEquals(400f, detectedPlus!!.origin.x, 1.5f)
        assertEquals(500f, detectedPlus.origin.y, 1.5f)
        assertEquals(300f, detectedPlus.yPosTip.y, 0.5f)
        assertEquals(700f, detectedPlus.yNegEnd.y, 1.5f)
        assertEquals(600f, detectedPlus.xPosTip.x, 0.5f)
        assertEquals(200f, detectedPlus.xNegEnd.x, 1.5f)

        val stretchedAxesTpl = AutoShapeRecognizer.transformArrowOrAxesPreservingHeadSize(
            toTouchPoints(plusAxes),
        ) { x, y -> (400f + (x - 400f) * 2.8f) to (500f + (y - 500f) * 0.55f) }
        assertNotNull(stretchedAxesTpl)
        val stretchedAxesPts = stretchedAxesTpl!!.points.map { Pt(it.x, it.y) }
        // Verify tips moved to exact stretched coordinates: +Y at (400, 390), +X at (960, 500)
        assertEquals(400f, stretchedAxesPts.first().x, 1.0f)
        assertEquals(390f, stretchedAxesPts.first().y, 1.0f)
        assertEquals(960f, stretchedAxesPts.last().x, 1.0f)
        assertEquals(500f, stretchedAxesPts.last().y, 1.0f)

        val (yHeadLen, yHeadW) = measureHeadAlongDir(stretchedAxesPts, stretchedAxesPts.first(), 0f, -1f)
        val (xHeadLen, xHeadW) = measureHeadAlongDir(stretchedAxesPts, stretchedAxesPts.last(), 1f, 0f)
        assertEquals("+Y head length must stay ~30 px even when squashed 0.55x vertically", 30f, yHeadLen, 2.0f)
        assertEquals("+Y head width must stay ~25.2 px even when stretched 2.8x horizontally", 25.2f, yHeadW, 2.0f)
        assertEquals("+X head length must stay ~30 px even when stretched 2.8x horizontally", 30f, xHeadLen, 2.0f)
        assertEquals("+X head width must stay ~25.2 px even when squashed 0.55x vertically", 25.2f, xHeadW, 2.0f)

        // 2. Repeated 2nd resize on the highly asymmetric (560x110) stretched (+) axes still succeeds!
        val resizedAgainTpl = AutoShapeRecognizer.transformArrowOrAxesPreservingHeadSize(
            stretchedAxesTpl,
        ) { x, y -> (400f + (x - 400f) * 0.5f) to (500f + (y - 500f) * 2.5f) }
        assertNotNull("Second resize on asymmetric stretched axes must still detect & preserve heads", resizedAgainTpl)
        val resizedAgainPts = resizedAgainTpl!!.points.map { Pt(it.x, it.y) }
        val (y2Len, y2W) = measureHeadAlongDir(resizedAgainPts, resizedAgainPts.first(), 0f, -1f)
        val (x2Len, x2W) = measureHeadAlongDir(resizedAgainPts, resizedAgainPts.last(), 1f, 0f)
        assertEquals(30f, y2Len, 2.0f)
        assertEquals(25.2f, y2W, 2.0f)
        assertEquals(30f, x2Len, 2.0f)
        assertEquals(25.2f, x2W, 2.0f)

        // 3. Short (+) axes (100x100), huge (+) axes (700x600), legacy (L) axes, and 30-deg rotated (+) axes
        val shortPlus = AutoShapeRecognizer.sampleCoordinateAxesFromEndpoints(
            Pt(300f, 300f), Pt(300f, 200f), Pt(300f, 400f), Pt(400f, 300f), Pt(200f, 300f),
        )
        assertNotNull(AutoShapeRecognizer.detectEditableCoordinateAxes(shortPlus))

        val hugePlus = AutoShapeRecognizer.sampleCoordinateAxesFromEndpoints(
            Pt(800f, 900f), Pt(800f, 200f), Pt(800f, 1500f), Pt(1500f, 900f), Pt(100f, 900f),
        )
        assertNotNull(AutoShapeRecognizer.detectEditableCoordinateAxes(hugePlus))

        val legacyLAxes = AutoShapeRecognizer.sampleCoordinateAxesFromEndpoints(
            Pt(200f, 500f), Pt(200f, 240f), Pt(200f, 500f), Pt(520f, 500f), Pt(200f, 500f),
        )
        val detectedL = AutoShapeRecognizer.detectEditableCoordinateAxes(legacyLAxes)
        assertNotNull(detectedL)
        assertEquals(200f, detectedL!!.yNegEnd.x, 1.5f)
        assertEquals(500f, detectedL.yNegEnd.y, 1.5f)

        val rad30 = Math.toRadians(30.0)
        val cos30 = cos(rad30).toFloat()
        val sin30 = sin(rad30).toFloat()
        val rotPlus = plusAxes.map { p ->
            val dx = p.x - origin.x
            val dy = p.y - origin.y
            Pt(origin.x + dx * cos30 - dy * sin30, origin.y + dx * sin30 + dy * cos30)
        }
        assertNotNull("Rotated coordinate axes must still be detected", AutoShapeRecognizer.detectEditableCoordinateAxes(rotPlus))

        // 4. Non-arrow shapes must return null so raw stroke resize is untouched
        val plainLine = (0..40).map { i -> Pt(100f + i * 10f, 300f) }
        assertNull(AutoShapeRecognizer.detectEditableArrowOrAxes(plainLine))
        assertNull(AutoShapeRecognizer.transformArrowOrAxesPreservingHeadSize(toTouchPoints(plainLine)) { x, y -> (x * 2f) to y })
        assertNull(AutoShapeRecognizer.detectEditableArrowOrAxes(sampleBox(100f, 100f, 400f, 300f)))
        assertNull(AutoShapeRecognizer.detectEditableArrowOrAxes(AutoShapeRecognizer.sampleQuadBezier(Pt(100f, 400f), Pt(300f, 180f), Pt(500f, 400f))))
        val sinWave = (0..80).map { i ->
            val t = i / 80f
            Pt(100f + t * 360f, 400f - 80f * sin(2.0 * PI * t).toFloat())
        }
        assertNull(AutoShapeRecognizer.detectEditableArrowOrAxes(sinWave))
    }

    @Test
    fun movesCurvedLineEndpointsKeepingOtherTwoPointsFixedAndArrowHeadConstant() {
        val p0 = Pt(100f, 400f)
        val pc = Pt(300f, 200f)
        val p1 = Pt(500f, 400f)
        val origApex = AutoShapeRecognizer.EditableCurve(p0, pc, p1, hasArrowHead = false).apex
        assertEquals(300f, origApex.x, 0.01f)
        assertEquals(300f, origApex.y, 0.01f)

        // 1. Moving end endpoint p1 to (700, 460) keeps BOTH p0 AND middle apex strictly fixed
        val (e0, ec, e1) = AutoShapeRecognizer.moveCurveEndpoint(p0, pc, p1, moveStart = false, targetPt = Pt(700f, 460f))
        val eApex = AutoShapeRecognizer.EditableCurve(e0, ec, e1, hasArrowHead = false).apex
        assertEquals(p0.x, e0.x, 0.01f)
        assertEquals(p0.y, e0.y, 0.01f)
        assertEquals(700f, e1.x, 0.01f)
        assertEquals(460f, e1.y, 0.01f)
        assertEquals(origApex.x, eApex.x, 0.01f)
        assertEquals(origApex.y, eApex.y, 0.01f)

        // Re-detecting the asymmetric curve recovers the exact 3 points on re-selection
        val rebuiltArc = AutoShapeRecognizer.sampleQuadBezier(e0, ec, e1)
        val redetectedArc = AutoShapeRecognizer.detectEditableCurve(rebuiltArc)
        assertNotNull(redetectedArc)
        assertEquals(e0.x, redetectedArc!!.p0.x, 1.0f)
        assertEquals(e1.x, redetectedArc.p1.x, 1.0f)
        assertEquals(origApex.x, redetectedArc.apex.x, 2.0f)
        assertEquals(origApex.y, redetectedArc.apex.y, 2.0f)

        // 2. Moving start endpoint p0 to (180, 320) keeps BOTH p1 AND middle apex strictly fixed
        val (s0, sc, s1) = AutoShapeRecognizer.moveCurveEndpoint(p0, pc, p1, moveStart = true, targetPt = Pt(180f, 320f))
        val sApex = AutoShapeRecognizer.EditableCurve(s0, sc, s1, hasArrowHead = true).apex
        assertEquals(180f, s0.x, 0.01f)
        assertEquals(320f, s0.y, 0.01f)
        assertEquals(p1.x, s1.x, 0.01f)
        assertEquals(p1.y, s1.y, 0.01f)
        assertEquals(origApex.x, sApex.x, 0.01f)
        assertEquals(origApex.y, sApex.y, 0.01f)

        // Rebuilt curved arrow preserves endpoints & fixed 30 px filled arrowhead
        val rebuiltArrow = AutoShapeRecognizer.sampleCurvedArrow(s0, sc, s1)
        assertEquals(s0.x, rebuiltArrow.first().x, 0.5f)
        assertEquals(s0.y, rebuiltArrow.first().y, 0.5f)
        assertEquals(s1.x, rebuiltArrow.last().x, 0.5f)
        assertEquals(s1.y, rebuiltArrow.last().y, 0.5f)
        val head = AutoShapeRecognizer.computeCurvedArrowHead(s0, sc, s1)
        assertEquals(
            AutoShapeRecognizer.FIXED_ARROW_HEAD_LEN_PX,
            hypot(head.tip.x - head.baseCenter.x, head.tip.y - head.baseCenter.y),
            0.05f,
        )
        val redetectedArrow = AutoShapeRecognizer.detectEditableCurve(rebuiltArrow)
        assertNotNull(redetectedArrow)
        assertTrue(redetectedArrow!!.hasArrowHead)
        assertEquals(origApex.x, redetectedArrow.apex.x, 3.0f)
        assertEquals(origApex.y, redetectedArrow.apex.y, 3.0f)

        // 3. Dragging an endpoint directly onto the opposite pinned endpoint clamps safely to minChordPx
        val (c0, cc, c1) = AutoShapeRecognizer.moveCurveEndpoint(p0, pc, p1, moveStart = false, targetPt = p0, minChordPx = 24f)
        val cApex = AutoShapeRecognizer.EditableCurve(c0, cc, c1, hasArrowHead = false).apex
        assertEquals(24f, hypot(c1.x - c0.x, c1.y - c0.y), 0.1f)
        assertEquals(origApex.x, cApex.x, 0.01f)
        assertEquals(origApex.y, cApex.y, 0.01f)
        assertFalse(cc.x.isNaN() || cc.y.isNaN())
    }

    @Test
    fun detectsStraightLineAndArrowSegmentsAndSnapsAngles() {
        // 1. Committed straight line -> EditableStraightSegment(hasArrowHead = false)
        val linePts = (0..30).map { i -> Pt(100f + i * 12f, 300f) }
        val segLine = AutoShapeRecognizer.detectEditableStraightSegment(linePts)
        assertNotNull(segLine)
        assertFalse(segLine!!.hasArrowHead)
        assertEquals(100f, segLine.start.x, 0.5f)
        assertEquals(460f, segLine.end.x, 0.5f)

        // 2. Committed straight arrow -> EditableStraightSegment(hasArrowHead = true)
        val arrowPts = AutoShapeRecognizer.recognize(
            (0..24).map { i -> Pt(100f + i * 12f, 300f) } + (1..8).map { i -> Pt(388f - i * 6f, 300f - i * 4f) },
        )!!.points
        val segArrow = AutoShapeRecognizer.detectEditableStraightSegment(arrowPts)
        assertNotNull(segArrow)
        assertTrue(segArrow!!.hasArrowHead)

        // 3. Curves, boxes, and coordinate axes must NOT be misclassified as straight segments
        assertNull(AutoShapeRecognizer.detectEditableStraightSegment(AutoShapeRecognizer.sampleQuadBezier(Pt(100f, 400f), Pt(300f, 200f), Pt(500f, 400f))))
        assertNull(AutoShapeRecognizer.detectEditableStraightSegment(sampleBox(100f, 100f, 400f, 300f)))
        val plusAxes = AutoShapeRecognizer.sampleCoordinateAxesFromEndpoints(
            Pt(400f, 500f), Pt(400f, 300f), Pt(400f, 700f), Pt(600f, 500f), Pt(200f, 500f),
        )
        assertNull(AutoShapeRecognizer.detectEditableStraightSegment(plusAxes))

        // 4. Endpoint angle snapping: 3 deg off horizontal snaps exact horizontal; 43 deg snaps exact 45 deg
        val snappedH = AutoShapeRecognizer.snapStraightSegmentEndpoint(Pt(100f, 300f), Pt(400f, 315f))
        assertEquals(300f, snappedH.y, 0.05f)
        val snapped45 = AutoShapeRecognizer.snapStraightSegmentEndpoint(Pt(100f, 300f), Pt(300f, 488f))
        assertEquals(snapped45.x - 100f, snapped45.y - 300f, 0.5f)
        // Minimum length safety clamp
        val clamped = AutoShapeRecognizer.snapStraightSegmentEndpoint(Pt(100f, 300f), Pt(102f, 301f), minLengthPx = 24f)
        assertEquals(24f, hypot(clamped.x - 100f, clamped.y - 300f), 0.1f)
    }

    @Test
    fun adjustsCoordinateAxesArmsAndOriginIndependently() {
        val base = AutoShapeRecognizer.EditableCoordinateAxes(
            origin = Pt(400f, 500f),
            yPosTip = Pt(400f, 300f),
            yNegEnd = Pt(400f, 700f),
            xPosTip = Pt(600f, 500f),
            xNegEnd = Pt(200f, 500f),
        )

        // 1. Extend +Y arm upward -> ONLY yPosTip changes; origin, -Y, +X, -X stay strictly fixed!
        val extendedY = AutoShapeRecognizer.adjustCoordinateAxesHandle(
            base,
            AutoShapeRecognizer.AxesHandleKind.Y_POS,
            Pt(455f, 180f), // off-axis X must be ignored (projected strictly onto Y axis)
        )
        assertEquals(400f, extendedY.yPosTip.x, 0.05f)
        assertEquals(180f, extendedY.yPosTip.y, 0.05f)
        assertEquals(base.origin, extendedY.origin)
        assertEquals(base.yNegEnd, extendedY.yNegEnd)
        assertEquals(base.xPosTip, extendedY.xPosTip)
        assertEquals(base.xNegEnd, extendedY.xNegEnd)

        // 2. Extend +X arm rightward -> ONLY xPosTip changes
        val extendedX = AutoShapeRecognizer.adjustCoordinateAxesHandle(
            base,
            AutoShapeRecognizer.AxesHandleKind.X_POS,
            Pt(760f, 540f),
        )
        assertEquals(760f, extendedX.xPosTip.x, 0.05f)
        assertEquals(500f, extendedX.xPosTip.y, 0.05f)
        assertEquals(base.yPosTip, extendedX.yPosTip)

        // 3. Pull -X arm back near origin -> cleanly snaps to 0 (no negative X arm)
        val collapsedNegX = AutoShapeRecognizer.adjustCoordinateAxesHandle(
            base,
            AutoShapeRecognizer.AxesHandleKind.X_NEG,
            Pt(392f, 500f),
        )
        assertEquals(base.origin, collapsedNegX.xNegEnd)

        // 4. Slide ORIGIN to (320, 560) -> outer bounds (top=300, bottom=700, left=200, right=600) stay aligned
        //    while the vertical bar moves to x=320 and the horizontal bar moves to y=560!
        val shiftedOrigin = AutoShapeRecognizer.adjustCoordinateAxesHandle(
            base,
            AutoShapeRecognizer.AxesHandleKind.ORIGIN,
            Pt(320f, 560f),
        )
        assertEquals(320f, shiftedOrigin.origin.x, 0.1f)
        assertEquals(560f, shiftedOrigin.origin.y, 0.1f)
        assertEquals(320f, shiftedOrigin.yPosTip.x, 0.1f)
        assertEquals(300f, shiftedOrigin.yPosTip.y, 0.1f)
        assertEquals(320f, shiftedOrigin.yNegEnd.x, 0.1f)
        assertEquals(700f, shiftedOrigin.yNegEnd.y, 0.1f)
        assertEquals(600f, shiftedOrigin.xPosTip.x, 0.1f)
        assertEquals(560f, shiftedOrigin.xPosTip.y, 0.1f)
        assertEquals(200f, shiftedOrigin.xNegEnd.x, 0.1f)
        assertEquals(560f, shiftedOrigin.xNegEnd.y, 0.1f)

        // Rebuilt stroke preserves both fixed-size arrowheads and re-detects cleanly!
        val rebuiltTpl = AutoShapeRecognizer.buildCoordinateAxesTouchPoints(shiftedOrigin, 0.5f, 1.0f, 1000L)
        val redetected = AutoShapeRecognizer.detectEditableCoordinateAxes(rebuiltTpl.points.map { Pt(it.x, it.y) })
        assertNotNull(redetected)
        assertEquals(320f, redetected!!.origin.x, 1.5f)
        assertEquals(560f, redetected.origin.y, 1.5f)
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
