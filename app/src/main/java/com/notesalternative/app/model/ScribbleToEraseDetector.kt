package com.notesalternative.app.model

import com.onyx.android.sdk.pen.data.TouchPointList
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure geometric Scribble-to-Erase (zig-zag / back-and-forth strike-out) detector.
 *
 * Uses rotation-invariant Douglas-Peucker simplification + sharp direction-reversal detection
 * (> 112 deg) + path-to-span density so:
 *  - Horizontal, vertical, and diagonal back-and-forth scribbles are reliably recognized.
 *  - Circles, rectangles, triangles, lines, arrows, checkmarks, underlines, and dots NEVER trigger.
 *  - Combined with PenManager's existing-stroke intersection check, scribbling on empty paper
 *    remains normal ink while scrubbing over existing ink cleanly erases it.
 */
object ScribbleToEraseDetector {

    data class Point2D(val x: Float, val y: Float)

    private const val MIN_POINTS = 10
    private const val MIN_BBOX_SPAN = 42f
    private const val MIN_TOTAL_LENGTH = 150f
    private const val MIN_DENSITY_RATIO = 2.15f
    private const val MIN_REVERSAL_SEG_LEN = 16f
    private const val SHARP_REVERSAL_MAX_DOT = -0.38f // cos(112.3 deg)
    private const val MIN_SHARP_REVERSALS = 3

    @JvmStatic
    fun isScribbleGesture(touchPointList: TouchPointList?): Boolean {
        val raw = touchPointList?.points ?: return false
        if (raw.size < MIN_POINTS) return false
        val pts = ArrayList<Point2D>(raw.size)
        for (p in raw) {
            if (p != null) {
                pts.add(Point2D(p.x, p.y))
            }
        }
        return isScribbleGesture(pts)
    }

    fun isScribbleGesture(points: List<Point2D>): Boolean {
        if (points.size < MIN_POINTS) return false

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var totalLen = 0f

        for (i in points.indices) {
            val p = points[i]
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
            if (i > 0) {
                val prev = points[i - 1]
                totalLen += hypot(p.x - prev.x, p.y - prev.y)
            }
        }

        val w = maxX - minX
        val h = maxY - minY
        val maxDim = max(w, h)
        if (maxDim < MIN_BBOX_SPAN || totalLen < MIN_TOTAL_LENGTH) {
            return false
        }

        // Real scribbles cover their own span multiple times back-and-forth
        if (totalLen / maxDim < MIN_DENSITY_RATIO) {
            return false
        }

        val epsilon = (maxDim * 0.055f).coerceIn(7f, 22f)
        val simplified = simplifyDouglasPeucker(points, epsilon)
        if (simplified.size < 5) {
            return false
        }

        // Extract meaningful non-tiny directed segments
        val segDx = ArrayList<Float>(simplified.size)
        val segDy = ArrayList<Float>(simplified.size)
        val segLen = ArrayList<Float>(simplified.size)
        for (i in 0 until simplified.size - 1) {
            val dx = simplified[i + 1].x - simplified[i].x
            val dy = simplified[i + 1].y - simplified[i].y
            val len = hypot(dx, dy)
            if (len >= MIN_REVERSAL_SEG_LEN) {
                segDx.add(dx / len)
                segDy.add(dy / len)
                segLen.add(len)
            }
        }
        if (segLen.size < MIN_SHARP_REVERSALS + 1) {
            return false
        }

        var sharpReversals = 0
        for (i in 0 until segLen.size - 1) {
            val dot = segDx[i] * segDx[i + 1] + segDy[i] * segDy[i + 1]
            if (dot <= SHARP_REVERSAL_MAX_DOT) {
                sharpReversals++
            }
        }

        return sharpReversals >= MIN_SHARP_REVERSALS
    }

    private fun simplifyDouglasPeucker(points: List<Point2D>, epsilon: Float): List<Point2D> {
        if (points.size <= 2) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true

        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.lastIndex)

        while (stack.isNotEmpty()) {
            val (start, end) = stack.removeLast()
            if (end - start <= 1) continue

            val a = points[start]
            val b = points[end]
            var maxDist = -1f
            var splitIdx = -1

            for (i in (start + 1) until end) {
                val d = perpendicularDistance(points[i], a, b)
                if (d > maxDist) {
                    maxDist = d
                    splitIdx = i
                }
            }

            if (maxDist > epsilon && splitIdx != -1) {
                keep[splitIdx] = true
                stack.addLast(start to splitIdx)
                stack.addLast(splitIdx to end)
            }
        }

        val out = ArrayList<Point2D>()
        for (i in points.indices) {
            if (keep[i]) out.add(points[i])
        }
        return out
    }

    private fun perpendicularDistance(p: Point2D, a: Point2D, b: Point2D): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6f) {
            return hypot(p.x - a.x, p.y - a.y)
        }
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = a.x + t * dx
        val projY = a.y + t * dy
        return hypot(p.x - projX, p.y - projY)
    }
}
