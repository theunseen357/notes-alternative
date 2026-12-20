package com.inkcraft.onyx.model

import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.data.TouchPointList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin geometric auto-shape recognizer for Hold-to-Snap drawing:
 * recognizes Straight Line (with ±6° H/V snap), Square, Rectangle, Circle, and Ellipse.
 */
object AutoShapeRecognizer {

    enum class RecognizedKind {
        LINE,
        RECTANGLE,
        SQUARE,
        CIRCLE,
        ELLIPSE,
    }

    enum class SnapOrientation {
        NONE,
        HORIZONTAL,
        VERTICAL,
    }

    data class Pt(val x: Float, val y: Float)

    data class RecognitionResult(
        val kind: RecognizedKind,
        val points: List<Pt>,
    )

    /**
     * Mutable-by-copy geometric representation used during live hold-and-drag shape adjustment
     * before lifting the stylus tip.
     */
    data class InteractiveShapeState(
        val kind: RecognizedKind,
        val anchorX: Float,
        val anchorY: Float,
        val endX: Float,
        val endY: Float,
        val rx: Float,
        val ry: Float,
        val baseRx: Float,
        val baseRy: Float,
        val initialTipDist: Float,
        val snapOrientation: SnapOrientation,
        val medianPressure: Float,
        val baseSize: Float,
        val baseTimestamp: Long,
        val fixedCornerX: Float = Float.NaN,
        val fixedCornerY: Float = Float.NaN,
        val grabOffsetX: Float = 0f,
        val grabOffsetY: Float = 0f,
        val isAspectSnapped: Boolean = false,
    )

    fun recognizeInteractive(source: TouchPointList): InteractiveShapeState? {
        val raw = source.points
        if (raw == null || raw.size < 6) return null
        val pts = raw.mapNotNull { p -> if (p != null) Pt(p.x, p.y) else null }
        val recognized = recognize(pts) ?: return null
        val pressures = raw.mapNotNull { it?.pressure }.filter { it > 0f }.sorted()
        val medianPressure = if (pressures.isNotEmpty()) pressures[pressures.size / 2] else 0.5f
        val baseSize = raw.firstOrNull()?.size?.takeIf { it > 0f } ?: 1.0f
        val baseTs = raw.firstOrNull()?.timestamp ?: System.currentTimeMillis()
        val lastTip = pts.last()

        return if (recognized.kind == RecognizedKind.LINE) {
            val first = recognized.points.first()
            val last = recognized.points.last()
            val snap = detectLineSnapOrientation(first.x, first.y, last.x, last.y)
            InteractiveShapeState(
                kind = RecognizedKind.LINE,
                anchorX = first.x,
                anchorY = first.y,
                endX = last.x,
                endY = last.y,
                rx = 0f,
                ry = 0f,
                baseRx = 0f,
                baseRy = 0f,
                initialTipDist = hypot(last.x - first.x, last.y - first.y).coerceAtLeast(24f),
                snapOrientation = snap,
                medianPressure = medianPressure,
                baseSize = baseSize,
                baseTimestamp = baseTs,
            )
        } else {
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (p in recognized.points) {
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
            }
            val cx = (minX + maxX) * 0.5f
            val cy = (minY + maxY) * 0.5f
            val rx = ((maxX - minX) * 0.5f).coerceAtLeast(16f)
            val ry = ((maxY - minY) * 0.5f).coerceAtLeast(16f)
            val initDist = hypot(lastTip.x - cx, lastTip.y - cy).coerceAtLeast(24f)

            val isFreeReshapeBox = recognized.kind == RecognizedKind.RECTANGLE ||
                recognized.kind == RecognizedKind.SQUARE ||
                recognized.kind == RecognizedKind.ELLIPSE

            if (isFreeReshapeBox) {
                val left = cx - rx
                val right = cx + rx
                val top = cy - ry
                val bottom = cy + ry
                val corners = arrayOf(
                    Pt(left, top) to Pt(right, bottom),
                    Pt(right, top) to Pt(left, bottom),
                    Pt(right, bottom) to Pt(left, top),
                    Pt(left, bottom) to Pt(right, top),
                )
                var bestPair = corners[2]
                var bestDist = Float.MAX_VALUE
                for (pair in corners) {
                    val d = hypot(lastTip.x - pair.first.x, lastTip.y - pair.first.y)
                    if (d < bestDist) {
                        bestDist = d
                        bestPair = pair
                    }
                }
                val dragCorner = bestPair.first
                val fixedCorner = bestPair.second
                InteractiveShapeState(
                    kind = recognized.kind,
                    anchorX = cx,
                    anchorY = cy,
                    endX = lastTip.x,
                    endY = lastTip.y,
                    rx = rx,
                    ry = ry,
                    baseRx = rx,
                    baseRy = ry,
                    initialTipDist = initDist,
                    snapOrientation = SnapOrientation.NONE,
                    medianPressure = medianPressure,
                    baseSize = baseSize,
                    baseTimestamp = baseTs,
                    fixedCornerX = fixedCorner.x,
                    fixedCornerY = fixedCorner.y,
                    grabOffsetX = dragCorner.x - lastTip.x,
                    grabOffsetY = dragCorner.y - lastTip.y,
                    isAspectSnapped = recognized.kind == RecognizedKind.SQUARE,
                )
            } else {
                InteractiveShapeState(
                    kind = recognized.kind,
                    anchorX = cx,
                    anchorY = cy,
                    endX = lastTip.x,
                    endY = lastTip.y,
                    rx = rx,
                    ry = ry,
                    baseRx = rx,
                    baseRy = ry,
                    initialTipDist = initDist,
                    snapOrientation = SnapOrientation.NONE,
                    medianPressure = medianPressure,
                    baseSize = baseSize,
                    baseTimestamp = baseTs,
                )
            }
        }
    }

    /**
     * Updates a live snapped shape as the user keeps holding and drags the stylus tip:
     *  - LINE: keeps start point anchored, freely adjusts length & angle, snapping cleanly
     *    within ±4.5° to exact HORIZONTAL or VERTICAL with snapOrientation reported for guides.
     *  - RECTANGLE / SQUARE / ELLIPSE: keeps the diagonally opposite corner anchored and lets
     *    the user freely reshape width AND height independently (turning squares into rectangles
     *    or vice versa) with a gentle ±4.5% 1:1 aspect snap guide.
     *  - CIRCLE: keeps center anchored and smoothly scales radius uniformly.
     */
    fun updateInteractiveTip(state: InteractiveShapeState, tipX: Float, tipY: Float): InteractiveShapeState {
        return when (state.kind) {
            RecognizedKind.LINE -> {
                val dx = tipX - state.anchorX
                val dy = tipY - state.anchorY
                val len = hypot(dx, dy)
                val snap = if (len >= 20f) detectLineSnapOrientation(state.anchorX, state.anchorY, tipX, tipY, 4.5) else SnapOrientation.NONE
                val endX = if (snap == SnapOrientation.VERTICAL) state.anchorX else tipX
                val endY = if (snap == SnapOrientation.HORIZONTAL) state.anchorY else tipY
                state.copy(endX = endX, endY = endY, snapOrientation = snap)
            }

            RecognizedKind.RECTANGLE,
            RecognizedKind.SQUARE,
            RecognizedKind.ELLIPSE,
            -> {
                val fx = if (state.fixedCornerX.isFinite()) state.fixedCornerX else (state.anchorX - state.rx)
                val fy = if (state.fixedCornerY.isFinite()) state.fixedCornerY else (state.anchorY - state.ry)
                val dragX = tipX + state.grabOffsetX
                val dragY = tipY + state.grabOffsetY

                val rawDx = dragX - fx
                val rawDy = dragY - fy
                val signX = if (rawDx >= 0f) 1f else -1f
                val signY = if (rawDy >= 0f) 1f else -1f
                var width = abs(rawDx).coerceAtLeast(32f)
                var height = abs(rawDy).coerceAtLeast(32f)

                val maxSide = max(width, height)
                val nearSquare = maxSide >= 48f && (abs(width - height) / maxSide) <= 0.045f
                if (nearSquare) {
                    val side = (width + height) * 0.5f
                    width = side
                    height = side
                }

                val signedW = signX * width
                val signedH = signY * height
                val nextKind = if (state.kind == RecognizedKind.ELLIPSE) {
                    RecognizedKind.ELLIPSE
                } else if (nearSquare) {
                    RecognizedKind.SQUARE
                } else {
                    RecognizedKind.RECTANGLE
                }

                state.copy(
                    kind = nextKind,
                    anchorX = fx + signedW * 0.5f,
                    anchorY = fy + signedH * 0.5f,
                    endX = tipX,
                    endY = tipY,
                    rx = width * 0.5f,
                    ry = height * 0.5f,
                    fixedCornerX = fx,
                    fixedCornerY = fy,
                    isAspectSnapped = nearSquare,
                )
            }

            RecognizedKind.CIRCLE -> {
                val curDist = hypot(tipX - state.anchorX, tipY - state.anchorY).coerceAtLeast(16f)
                val scale = (curDist / state.initialTipDist.coerceAtLeast(16f)).coerceIn(0.20f, 5.0f)
                val radius = (state.baseRx * scale).coerceAtLeast(16f)
                state.copy(
                    endX = tipX,
                    endY = tipY,
                    rx = radius,
                    ry = radius,
                )
            }
        }
    }

    fun buildTouchPoints(state: InteractiveShapeState): TouchPointList {
        val pts = when (state.kind) {
            RecognizedKind.LINE -> sampleLine(state.anchorX, state.anchorY, state.endX, state.endY)
            RecognizedKind.RECTANGLE, RecognizedKind.SQUARE -> sampleRect(
                state.anchorX - state.rx,
                state.anchorY - state.ry,
                state.anchorX + state.rx,
                state.anchorY + state.ry,
            )
            RecognizedKind.CIRCLE, RecognizedKind.ELLIPSE -> sampleEllipse(
                state.anchorX,
                state.anchorY,
                state.rx,
                state.ry,
            )
        }
        val out = TouchPointList()
        pts.forEachIndexed { idx, p ->
            out.add(TouchPoint(p.x, p.y, state.medianPressure, state.baseSize, state.baseTimestamp + idx * 4L))
        }
        return out
    }

    private fun detectLineSnapOrientation(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        toleranceDeg: Double = 6.0,
    ): SnapOrientation {
        val absAngle = abs(Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())))
        return when {
            absAngle <= toleranceDeg || abs(absAngle - 180.0) <= toleranceDeg -> SnapOrientation.HORIZONTAL
            abs(absAngle - 90.0) <= toleranceDeg -> SnapOrientation.VERTICAL
            else -> SnapOrientation.NONE
        }
    }

    fun recognizeTouchPoints(source: TouchPointList): Pair<RecognizedKind, TouchPointList>? {
        val raw = source.points
        if (raw == null || raw.size < 6) return null
        val pts = raw.mapNotNull { p -> if (p != null) Pt(p.x, p.y) else null }
        val recognized = recognize(pts) ?: return null

        // Compute median pressure & size so snapped shape renders naturally with Fountain/Brush/Pencil
        val pressures = raw.mapNotNull { it?.pressure }.filter { it > 0f }.sorted()
        val medianPressure = if (pressures.isNotEmpty()) pressures[pressures.size / 2] else 0.5f
        val baseSize = raw.firstOrNull()?.size?.takeIf { it > 0f } ?: 1.0f
        val baseTs = raw.firstOrNull()?.timestamp ?: System.currentTimeMillis()

        val out = TouchPointList()
        recognized.points.forEachIndexed { idx, p ->
            out.add(TouchPoint(p.x, p.y, medianPressure, baseSize, baseTs + idx * 4L))
        }
        return recognized.kind to out
    }

    fun recognize(points: List<Pt>): RecognitionResult? {
        if (points.size < 6) return null

        // Strip trailing motionless hold points so end-point / closure math reflects the drawn shape
        val trimmed = trimTrailingDwell(points)
        if (trimmed.size < 5) return null

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var pathLen = 0f
        for (i in trimmed.indices) {
            val p = trimmed[i]
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
            if (i > 0) {
                pathLen += hypot(p.x - trimmed[i - 1].x, p.y - trimmed[i - 1].y)
            }
        }

        val w = maxX - minX
        val h = maxY - minY
        val start = trimmed.first()
        val end = trimmed.last()
        val chord = hypot(end.x - start.x, end.y - start.y)

        // 1. Straight Line detection
        if (chord >= 55f && pathLen <= chord * 1.18f) {
            var maxDev = 0f
            for (p in trimmed) {
                val d = pointToSegmentDistance(p.x, p.y, start.x, start.y, end.x, end.y)
                if (d > maxDev) maxDev = d
            }
            val lineTolerance = max(18f, chord * 0.07f)
            if (maxDev <= lineTolerance) {
                var x1 = start.x
                var y1 = start.y
                var x2 = end.x
                var y2 = end.y
                val angleDeg = Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble()))
                val absAngle = abs(angleDeg)
                if (absAngle <= 6.0 || abs(absAngle - 180.0) <= 6.0) {
                    val midY = (y1 + y2) / 2f
                    y1 = midY
                    y2 = midY
                } else if (abs(absAngle - 90.0) <= 6.0) {
                    val midX = (x1 + x2) / 2f
                    x1 = midX
                    x2 = midX
                }
                return RecognitionResult(RecognizedKind.LINE, sampleLine(x1, y1, x2, y2))
            }
        }

        // 2. Closed Loop detection (Rectangle / Square / Circle / Ellipse)
        val maxDim = max(w, h)
        val minDim = min(w, h)
        if (maxDim < 60f || minDim < 36f) return null
        val closeGap = hypot(end.x - start.x, end.y - start.y)
        val maxCloseGap = max(60f, maxDim * 0.34f)
        if (closeGap > maxCloseGap) return null
        if (pathLen < 1.35f * (w + h)) return null

        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        val rx = w / 2f
        val ry = h / 2f
        val minR = min(rx, ry).coerceAtLeast(1f)

        // Check quadrant coverage (all 4 quadrants around center must have points)
        var qMask = 0
        var sumEllipseSq = 0.0
        var sumRectSq = 0.0
        val cornerMinDist = FloatArray(4) { Float.MAX_VALUE }
        val corners = arrayOf(
            Pt(minX, minY),
            Pt(maxX, minY),
            Pt(maxX, maxY),
            Pt(minX, maxY),
        )
        val edgeHitCounts = IntArray(4)
        val edgeBand = max(14f, minR * 0.28f)

        for (p in trimmed) {
            val dx = p.x - cx
            val dy = p.y - cy
            val q = (if (dx >= 0f) 1 else 0) or (if (dy >= 0f) 2 else 0)
            qMask = qMask or (1 shl q)

            val nx = dx / rx
            val ny = dy / ry
            val rNorm = hypot(nx, ny)
            val eErr = (rNorm - 1f).toDouble()
            sumEllipseSq += eErr * eErr

            val dLeft = abs(p.x - minX)
            val dRight = abs(maxX - p.x)
            val dTop = abs(p.y - minY)
            val dBottom = abs(maxY - p.y)
            val minEdge = min(min(dLeft, dRight), min(dTop, dBottom))
            val rErr = (minEdge / minR).toDouble()
            sumRectSq += rErr * rErr

            if (dLeft <= edgeBand) edgeHitCounts[0]++
            if (dRight <= edgeBand) edgeHitCounts[1]++
            if (dTop <= edgeBand) edgeHitCounts[2]++
            if (dBottom <= edgeBand) edgeHitCounts[3]++

            for (cIdx in 0..3) {
                val cd = hypot(p.x - corners[cIdx].x, p.y - corners[cIdx].y)
                if (cd < cornerMinDist[cIdx]) cornerMinDist[cIdx] = cd
            }
        }

        if (qMask != 0b1111) return null

        val ellipseRms = sqrt(sumEllipseSq / trimmed.size).toFloat()
        val rectRms = sqrt(sumRectSq / trimmed.size).toFloat()
        val cornersVisited = cornerMinDist.count { it <= minR * 0.30f }
        val allFourEdgesCovered = edgeHitCounts.all { it >= max(2, trimmed.size / 25) }

        val isRectCandidate = allFourEdgesCovered && cornersVisited >= 3 && rectRms <= 0.22f
        val isEllipseCandidate = ellipseRms <= 0.24f

        if (isRectCandidate && (!isEllipseCandidate || rectRms <= ellipseRms + 0.04f)) {
            val ratio = minDim / maxDim
            return if (ratio >= 0.85f) {
                val half = (w + h) / 4f
                RecognitionResult(
                    RecognizedKind.SQUARE,
                    sampleRect(cx - half, cy - half, cx + half, cy + half),
                )
            } else {
                RecognitionResult(
                    RecognizedKind.RECTANGLE,
                    sampleRect(minX, minY, maxX, maxY),
                )
            }
        }

        if (isEllipseCandidate) {
            val ratio = minDim / maxDim
            return if (ratio >= 0.84f) {
                val radius = (rx + ry) / 2f
                RecognitionResult(
                    RecognizedKind.CIRCLE,
                    sampleEllipse(cx, cy, radius, radius),
                )
            } else {
                RecognitionResult(
                    RecognizedKind.ELLIPSE,
                    sampleEllipse(cx, cy, rx, ry),
                )
            }
        }

        return null
    }

    private fun trimTrailingDwell(points: List<Pt>): List<Pt> {
        val last = points.last()
        var endIdx = points.lastIndex
        while (endIdx > 4 && hypot(points[endIdx - 1].x - last.x, points[endIdx - 1].y - last.y) < 4f) {
            endIdx--
        }
        return points.subList(0, endIdx + 1)
    }

    private fun sampleLine(x1: Float, y1: Float, x2: Float, y2: Float): List<Pt> {
        val len = hypot(x2 - x1, y2 - y1)
        val steps = (len / 6f).toInt().coerceIn(12, 160)
        return (0..steps).map { i ->
            val t = i.toFloat() / steps.toFloat()
            Pt(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t)
        }
    }

    private fun sampleRect(l: Float, t: Float, r: Float, b: Float): List<Pt> {
        val out = mutableListOf<Pt>()
        fun addSeg(x1: Float, y1: Float, x2: Float, y2: Float, includeFirst: Boolean) {
            val len = hypot(x2 - x1, y2 - y1)
            val steps = (len / 8f).toInt().coerceIn(8, 60)
            val start = if (includeFirst) 0 else 1
            for (i in start..steps) {
                val f = i.toFloat() / steps.toFloat()
                out += Pt(x1 + (x2 - x1) * f, y1 + (y2 - y1) * f)
            }
        }
        addSeg(l, t, r, t, true)
        addSeg(r, t, r, b, false)
        addSeg(r, b, l, b, false)
        addSeg(l, b, l, t, false)
        return out
    }

    private fun sampleEllipse(cx: Float, cy: Float, rx: Float, ry: Float): List<Pt> {
        val steps = 96
        return (0..steps).map { i ->
            val angle = (2.0 * PI * i.toDouble()) / steps.toDouble()
            Pt(
                cx + (rx * cos(angle)).toFloat(),
                cy + (ry * sin(angle)).toFloat(),
            )
        }
    }

    private fun pointToSegmentDistance(
        px: Float,
        py: Float,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
    ): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 0.0001f) return hypot(px - x1, py - y1)
        val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = x1 + t * dx
        val projY = y1 + t * dy
        return hypot(px - projX, py - projY)
    }
}
