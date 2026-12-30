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
