package com.notesalternative.app

import com.notesalternative.app.model.ScribbleToEraseDetector
import com.notesalternative.app.model.ScribbleToEraseDetector.Point2D
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class ScribbleToEraseDetectorTest {

    private fun interpolatePolyline(vertices: List<Point2D>, stepsPerSeg: Int = 6): List<Point2D> {
        val out = ArrayList<Point2D>()
        for (i in 0 until vertices.size - 1) {
            val a = vertices[i]
            val b = vertices[i + 1]
            for (s in 0 until stepsPerSeg) {
                val t = s.toFloat() / stepsPerSeg
                out.add(Point2D(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
            }
        }
        out.add(vertices.last())
        return out
    }

    @Test
    fun detectsHorizontalBackAndForthScribble() {
        val pts = interpolatePolyline(
            listOf(
                Point2D(100f, 200f),
                Point2D(280f, 205f),
                Point2D(105f, 220f),
                Point2D(275f, 228f),
                Point2D(110f, 240f),
            ),
        )
        assertTrue(ScribbleToEraseDetector.isScribbleGesture(pts))
    }

    @Test
    fun detectsDiagonalZigZagCrossOut() {
        val pts = interpolatePolyline(
            listOf(
                Point2D(100f, 100f),
                Point2D(140f, 190f),
                Point2D(155f, 105f),
                Point2D(195f, 195f),
                Point2D(210f, 110f),
                Point2D(250f, 195f),
            ),
        )
        assertTrue(ScribbleToEraseDetector.isScribbleGesture(pts))
    }

    @Test
    fun rejectsStraightLineAndUnderline() {
        val line = interpolatePolyline(listOf(Point2D(50f, 100f), Point2D(450f, 104f)), stepsPerSeg = 20)
        assertFalse(ScribbleToEraseDetector.isScribbleGesture(line))
    }

    @Test
    fun rejectsSmoothCircle() {
        val pts = ArrayList<Point2D>()
        val n = 60
        for (i in 0..n) {
            val a = (2.0 * PI * i / n).toFloat()
            pts.add(Point2D(300f + 120f * cos(a), 300f + 120f * sin(a)))
        }
        assertFalse(ScribbleToEraseDetector.isScribbleGesture(pts))
    }

    @Test
    fun rejectsRectangleBox() {
        val box = interpolatePolyline(
            listOf(
                Point2D(100f, 100f),
                Point2D(320f, 100f),
                Point2D(320f, 260f),
                Point2D(100f, 260f),
                Point2D(100f, 100f),
            ),
            stepsPerSeg = 10,
        )
        assertFalse(ScribbleToEraseDetector.isScribbleGesture(box))
    }

    @Test
    fun rejectsTinyAccidentalJitter() {
        val tiny = interpolatePolyline(
            listOf(
                Point2D(100f, 100f),
                Point2D(112f, 102f),
                Point2D(101f, 105f),
                Point2D(113f, 107f),
                Point2D(102f, 110f),
            ),
            stepsPerSeg = 3,
        )
        assertFalse(ScribbleToEraseDetector.isScribbleGesture(tiny))
    }
}
