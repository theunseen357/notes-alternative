package com.notesalternative.app.model

import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.data.TouchPointList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin geometric auto-shape recognizer for Hold-to-Snap drawing:
 * recognizes Straight Line & Arrow (with ±6° H/V snap), Triangle, Square, Rectangle, Circle, and Ellipse.
 */
object AutoShapeRecognizer {

    enum class RecognizedKind {
        LINE,
        ARROW,
        TRIANGLE,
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

    /**
     * Exact page-space grid/line lattice matching [TemplateRenderer] so Hold-to-Snap shapes
     * align with 0.0 px precision onto Grid, Medium Grid, Small Grid, Dotted, Lined, and Cornell pages.
     * Supports repeated A4 pages in Infinite Scroll notebooks via [repeatPageHeight].
     */
    data class GridSnapSpec(
        val originX: Float,
        val originY: Float,
        val stepX: Float,
        val stepY: Float,
        val minX: Float,
        val maxX: Float,
        val minY: Float,
        val maxY: Float,
        val repeatPageHeight: Float = 0f,
    ) {
        fun snapX(x: Float): Float {
            if (stepX <= 0f) return x
            val snapped = originX + round((x - originX) / stepX) * stepX
            return snapped.coerceIn(minX, maxX)
        }

        fun snapY(y: Float): Float {
            if (stepY <= 0f) return y
            if (repeatPageHeight > 0f) {
                val pageIdx = floor((y / repeatPageHeight).toDouble()).toInt().coerceAtLeast(0)
                val pageBaseY = pageIdx * repeatPageHeight
                val localY = y - pageBaseY
                val localSnapped = (originY + round((localY - originY) / stepY) * stepY)
                    .coerceIn(minY, maxY)
                return pageBaseY + localSnapped
            }
            val snapped = originY + round((y - originY) / stepY) * stepY
            return snapped.coerceIn(minY, maxY)
        }

        fun snapPoint(p: Pt): Pt = Pt(snapX(p.x), snapY(p.y))

        val primaryStep: Float
            get() = when {
                stepX > 0f && stepY > 0f -> min(stepX, stepY)
                stepX > 0f -> stepX
                else -> stepY
            }
    }

    fun buildGridSnapSpec(
        pageWidth: Int,
        pageHeight: Int,
        template: PageTemplate?,
        repeatPageHeight: Float = 0f,
    ): GridSnapSpec? {
        if (pageWidth <= 0 || pageHeight <= 0 || template == null) return null
        return when (template) {
            PageTemplate.GRID,
            PageTemplate.MEDIUM_GRID,
            PageTemplate.SMALL_GRID,
            -> {
                val g = TemplateRenderer.computeTemplateGridForPage(pageWidth, pageHeight, template) ?: return null
                GridSnapSpec(
                    originX = g.left,
                    originY = g.top,
                    stepX = g.step,
                    stepY = g.step,
                    minX = g.left,
                    maxX = g.right,
                    minY = g.top,
                    maxY = g.bottom,
                    repeatPageHeight = repeatPageHeight,
                )
            }

            PageTemplate.DOTTED -> {
                val step = max(44f, pageWidth / 24f)
                val margin = step * 0.7f
                val maxCol = floor(((pageWidth - margin - margin) / step).toDouble()).toInt().coerceAtLeast(0)
                val maxRow = floor(((pageHeight - margin - margin) / step).toDouble()).toInt().coerceAtLeast(0)
                GridSnapSpec(
                    originX = margin,
                    originY = margin,
                    stepX = step,
                    stepY = step,
                    minX = margin,
                    maxX = margin + maxCol * step,
                    minY = margin,
                    maxY = margin + maxRow * step,
                    repeatPageHeight = repeatPageHeight,
                )
            }

            PageTemplate.LINED -> {
                val spacing = max(48f, pageHeight / 28f)
                val topMargin = spacing * 1.8f
                val maxRow = floor(((pageHeight - spacing * 0.5f - topMargin) / spacing).toDouble()).toInt().coerceAtLeast(0)
                GridSnapSpec(
                    originX = 0f,
                    originY = topMargin,
                    stepX = 0f,
                    stepY = spacing,
                    minX = 0f,
                    maxX = pageWidth.toFloat(),
                    minY = topMargin,
                    maxY = topMargin + maxRow * spacing,
                    repeatPageHeight = repeatPageHeight,
                )
            }

            PageTemplate.WIDE_LINED -> {
                val spacing = max(64f, pageHeight / 20f)
                val topMargin = spacing * 1.8f
                val maxRow = floor(((pageHeight - spacing * 0.5f - topMargin) / spacing).toDouble()).toInt().coerceAtLeast(0)
                GridSnapSpec(
                    originX = 0f,
                    originY = topMargin,
                    stepX = 0f,
                    stepY = spacing,
                    minX = 0f,
                    maxX = pageWidth.toFloat(),
                    minY = topMargin,
                    maxY = topMargin + maxRow * spacing,
                    repeatPageHeight = repeatPageHeight,
                )
            }

            PageTemplate.CORNELL -> {
                val headerY = pageHeight * 0.10f
                val summaryY = pageHeight * 0.82f
                val spacing = max(48f, (summaryY - headerY) / 22f)
                val startY = headerY + spacing
                val maxRow = floor(((pageHeight - spacing * 0.4f - startY) / spacing).toDouble()).toInt().coerceAtLeast(0)
                GridSnapSpec(
                    originX = 0f,
                    originY = startY,
                    stepX = 0f,
                    stepY = spacing,
                    minX = 0f,
                    maxX = pageWidth.toFloat(),
                    minY = headerY,
                    maxY = startY + maxRow * spacing,
                    repeatPageHeight = repeatPageHeight,
                )
            }

            PageTemplate.BLANK -> null
        }
    }

    data class RecognitionResult(
        val kind: RecognizedKind,
        val points: List<Pt>,
        val arrowTip: Pt? = null,
        val triangleVertices: List<Pt> = emptyList(),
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
        val triNormPts: List<Pt> = emptyList(),
    )

    fun recognizeInteractive(
        source: TouchPointList,
        gridSnap: GridSnapSpec? = null,
    ): InteractiveShapeState? {
        val raw = source.points
        if (raw == null || raw.size < 6) return null
        val pts = raw.mapNotNull { p -> if (p != null) Pt(p.x, p.y) else null }
        val recognized = recognize(pts) ?: return null
        val pressures = raw.mapNotNull { it?.pressure }.filter { it > 0f }.sorted()
        val medianPressure = if (pressures.isNotEmpty()) pressures[pressures.size / 2] else 0.5f
        val baseSize = raw.firstOrNull()?.size?.takeIf { it > 0f } ?: 1.0f
        val baseTs = raw.firstOrNull()?.timestamp ?: System.currentTimeMillis()
        val lastTip = pts.last()

        return if (recognized.kind == RecognizedKind.LINE || recognized.kind == RecognizedKind.ARROW) {
            val rawFirst = recognized.points.first()
            val rawEnd = if (recognized.kind == RecognizedKind.ARROW) {
                recognized.arrowTip ?: recognized.points.last()
            } else {
                recognized.points.last()
            }
            val first = gridSnap?.snapPoint(rawFirst) ?: rawFirst
            var endPt = gridSnap?.snapPoint(rawEnd) ?: rawEnd
            if (hypot(endPt.x - first.x, endPt.y - first.y) < 12f) {
                endPt = rawEnd
            }
            val snap = detectLineSnapOrientation(first.x, first.y, endPt.x, endPt.y)
            InteractiveShapeState(
                kind = recognized.kind,
                anchorX = first.x,
                anchorY = first.y,
                endX = endPt.x,
                endY = endPt.y,
                rx = 0f,
                ry = 0f,
                baseRx = 0f,
                baseRy = 0f,
                initialTipDist = hypot(endPt.x - first.x, endPt.y - first.y).coerceAtLeast(24f),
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
            val snappedTriVerts = if (recognized.kind == RecognizedKind.TRIANGLE && recognized.triangleVertices.size == 3 && gridSnap != null) {
                val cand = recognized.triangleVertices.map { gridSnap.snapPoint(it) }
                val area2 = abs((cand[1].x - cand[0].x) * (cand[2].y - cand[0].y) - (cand[1].y - cand[0].y) * (cand[2].x - cand[0].x))
                if (area2 >= 400f) cand else recognized.triangleVertices
            } else {
                recognized.triangleVertices
            }
            val boundsSource = if (snappedTriVerts.size == 3) snappedTriVerts else recognized.points
            for (p in boundsSource) {
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
            }
            if (gridSnap != null && recognized.kind != RecognizedKind.TRIANGLE && recognized.kind != RecognizedKind.CIRCLE) {
                val sMinX = gridSnap.snapX(minX)
                val sMaxX = gridSnap.snapX(maxX)
                val sMinY = gridSnap.snapY(minY)
                val sMaxY = gridSnap.snapY(maxY)
                if (sMaxX - sMinX >= 24f) {
                    minX = sMinX
                    maxX = sMaxX
                }
                if (sMaxY - sMinY >= 24f) {
                    minY = sMinY
                    maxY = sMaxY
                }
            }
            var cx = (minX + maxX) * 0.5f
            var cy = (minY + maxY) * 0.5f
            var rx = ((maxX - minX) * 0.5f).coerceAtLeast(16f)
            var ry = ((maxY - minY) * 0.5f).coerceAtLeast(16f)

            if (gridSnap != null && recognized.kind == RecognizedKind.CIRCLE) {
                cx = gridSnap.snapX(cx)
                cy = gridSnap.snapY(cy)
                val halfStep = (gridSnap.primaryStep * 0.5f).coerceAtLeast(16f)
                val snappedR = (round(rx / halfStep) * halfStep).coerceAtLeast(halfStep)
                rx = snappedR
                ry = snappedR
            }
            val initDist = hypot(lastTip.x - cx, lastTip.y - cy).coerceAtLeast(24f)

            val triNorms = if (recognized.kind == RecognizedKind.TRIANGLE && snappedTriVerts.size == 3) {
                val boxW = (rx * 2f).coerceAtLeast(1f)
                val boxH = (ry * 2f).coerceAtLeast(1f)
                val left = cx - rx
                val top = cy - ry
                snappedTriVerts.map { v ->
                    Pt(((v.x - left) / boxW).coerceIn(0f, 1f), ((v.y - top) / boxH).coerceIn(0f, 1f))
                }
            } else {
                emptyList()
            }

            val isFreeReshapeBox = recognized.kind == RecognizedKind.RECTANGLE ||
                recognized.kind == RecognizedKind.SQUARE ||
                recognized.kind == RecognizedKind.ELLIPSE ||
                recognized.kind == RecognizedKind.TRIANGLE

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
                    triNormPts = triNorms,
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
     * Updates a live snapped shape as the user keeps holding and drags the stylus tip.
     * When [gridSnap] is provided, endpoints / corners / circle radius snap magnetically to exact
     * template grid intersections and ruled lines.
     */
    fun updateInteractiveTip(
        state: InteractiveShapeState,
        tipX: Float,
        tipY: Float,
        gridSnap: GridSnapSpec? = null,
    ): InteractiveShapeState {
        return when (state.kind) {
            RecognizedKind.LINE,
            RecognizedKind.ARROW,
            -> {
                if (gridSnap != null) {
                    var sx = gridSnap.snapX(tipX)
                    var sy = gridSnap.snapY(tipY)
                    // Still allow H/V orthogonal snapping on single-axis templates (e.g. Lined paper)
                    val len = hypot(sx - state.anchorX, sy - state.anchorY)
                    val snap = if (len >= 16f) {
                        detectLineSnapOrientation(state.anchorX, state.anchorY, sx, sy, 4.5)
                    } else {
                        SnapOrientation.NONE
                    }
                    if (snap == SnapOrientation.VERTICAL && gridSnap.stepX <= 0f) sx = state.anchorX
                    if (snap == SnapOrientation.HORIZONTAL && gridSnap.stepY <= 0f) sy = state.anchorY
                    state.copy(endX = sx, endY = sy, snapOrientation = snap)
                } else {
                    val dx = tipX - state.anchorX
                    val dy = tipY - state.anchorY
                    val len = hypot(dx, dy)
                    val snap = if (len >= 20f) detectLineSnapOrientation(state.anchorX, state.anchorY, tipX, tipY, 4.5) else SnapOrientation.NONE
                    val endX = if (snap == SnapOrientation.VERTICAL) state.anchorX else tipX
                    val endY = if (snap == SnapOrientation.HORIZONTAL) state.anchorY else tipY
                    state.copy(endX = endX, endY = endY, snapOrientation = snap)
                }
            }

            RecognizedKind.RECTANGLE,
            RecognizedKind.SQUARE,
            RecognizedKind.ELLIPSE,
            RecognizedKind.TRIANGLE,
            -> {
                val rawFx = if (state.fixedCornerX.isFinite()) state.fixedCornerX else (state.anchorX - state.rx)
                val rawFy = if (state.fixedCornerY.isFinite()) state.fixedCornerY else (state.anchorY - state.ry)
                val fx = gridSnap?.snapX(rawFx) ?: rawFx
                val fy = gridSnap?.snapY(rawFy) ?: rawFy
                val rawDragX = tipX + state.grabOffsetX
                val rawDragY = tipY + state.grabOffsetY
                val dragX = gridSnap?.snapX(rawDragX) ?: rawDragX
                val dragY = gridSnap?.snapY(rawDragY) ?: rawDragY

                val rawDx = dragX - fx
                val rawDy = dragY - fy
                val signX = if (rawDx >= 0f) 1f else -1f
                val signY = if (rawDy >= 0f) 1f else -1f
                val minW = if (gridSnap != null && gridSnap.stepX > 0f) max(32f, gridSnap.stepX) else 32f
                val minH = if (gridSnap != null && gridSnap.stepY > 0f) max(32f, gridSnap.stepY) else 32f
                var width = abs(rawDx).coerceAtLeast(minW)
                var height = abs(rawDy).coerceAtLeast(minH)

                val maxSide = max(width, height)
                val nearSquare = state.kind != RecognizedKind.TRIANGLE &&
                    maxSide >= 48f &&
                    (abs(width - height) / maxSide) <= 0.045f
                if (nearSquare && gridSnap == null) {
                    val side = (width + height) * 0.5f
                    width = side
                    height = side
                } else if (nearSquare && gridSnap != null && gridSnap.stepX > 0f && gridSnap.stepY > 0f) {
                    // Snap to exact equal grid cell count when square-locked on square grids
                    val cells = round(((width + height) * 0.5f) / gridSnap.stepX).coerceAtLeast(1f)
                    width = cells * gridSnap.stepX
                    height = cells * gridSnap.stepY
                }

                val signedW = signX * width
                val signedH = signY * height
                val nextKind = when (state.kind) {
                    RecognizedKind.ELLIPSE -> RecognizedKind.ELLIPSE
                    RecognizedKind.TRIANGLE -> RecognizedKind.TRIANGLE
                    else -> if (nearSquare) RecognizedKind.SQUARE else RecognizedKind.RECTANGLE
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
                val rawRadius = (state.baseRx * scale).coerceAtLeast(16f)
                val radius = if (gridSnap != null && gridSnap.primaryStep > 0f) {
                    val halfStep = (gridSnap.primaryStep * 0.5f).coerceAtLeast(16f)
                    (round(rawRadius / halfStep) * halfStep).coerceAtLeast(halfStep)
                } else {
                    rawRadius
                }
                state.copy(
                    endX = tipX,
                    endY = tipY,
                    rx = radius,
                    ry = radius,
                )
            }
        }
    }

    fun computeArrowWings(x1: Float, y1: Float, x2: Float, y2: Float): Pair<Pt, Pt> {
        val len = hypot(x2 - x1, y2 - y1).coerceAtLeast(1f)
        val ux = (x2 - x1) / len
        val uy = (y2 - y1) / len
        val wingLen = (len * 0.16f).coerceIn(22f, 56f)
        val angle = Math.toRadians(28.0)
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        val bx = -ux
        val by = -uy
        val wx1 = x2 + (bx * c - by * s) * wingLen
        val wy1 = y2 + (bx * s + by * c) * wingLen
        val wx2 = x2 + (bx * c + by * s) * wingLen
        val wy2 = y2 + (-bx * s + by * c) * wingLen
        return Pt(wx1, wy1) to Pt(wx2, wy2)
    }

    fun resolveTriangleVertices(state: InteractiveShapeState): List<Pt> {
        val left = state.anchorX - state.rx
        val top = state.anchorY - state.ry
        val width = state.rx * 2f
        val height = state.ry * 2f
        val norms = if (state.triNormPts.size == 3) {
            state.triNormPts
        } else {
            listOf(Pt(0.5f, 0f), Pt(1f, 1f), Pt(0f, 1f))
        }
        return norms.map { n -> Pt(left + n.x * width, top + n.y * height) }
    }

    fun buildTouchPoints(state: InteractiveShapeState): TouchPointList {
        val pts = when (state.kind) {
            RecognizedKind.LINE -> sampleLine(state.anchorX, state.anchorY, state.endX, state.endY)
            RecognizedKind.ARROW -> sampleArrow(state.anchorX, state.anchorY, state.endX, state.endY)
            RecognizedKind.TRIANGLE -> {
                val verts = resolveTriangleVertices(state)
                sampleTriangle(verts[0], verts[1], verts[2])
            }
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

    /**
     * Fast pure-geometry check identifying whether a stroke's points form a closed circle or ellipse
     * (including ellipses that have been rotated or scaled in Lasso) so Lasso can display the exact
     * horizontal & vertical dashed center axes + center dot while positioning it.
     */
    fun isClosedOvalPoints(points: List<Pt>): Boolean {
        if (points.size < 24) return false
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in points) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        val w = maxX - minX
        val h = maxY - minY
        if (w < 28f || h < 28f) return false
        val maxDim = max(w, h)
        val closeGap = hypot(points.last().x - points.first().x, points.last().y - points.first().y)
        if (closeGap > max(24f, maxDim * 0.16f)) return false

        // 1. Axis-aligned circle / ellipse fit
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val rx = w * 0.5f
        val ry = h * 0.5f
        var qMask = 0
        var sumSq = 0.0
        for (p in points) {
            val dx = p.x - cx
            val dy = p.y - cy
            val q = (if (dx >= 0f) 1 else 0) or (if (dy >= 0f) 2 else 0)
            qMask = qMask or (1 shl q)
            val err = hypot(dx / rx, dy / ry) - 1f
            sumSq += err * err
        }
        if (qMask != 0b1111) return false
        val axisRms = sqrt(sumSq / points.size).toFloat()
        if (axisRms <= 0.10f) return true

        // 2. Rotated ellipse fit via 2x2 principal-axis orientation (handles ellipses rotated in Lasso)
        var meanX = 0.0
        var meanY = 0.0
        for (p in points) {
            meanX += p.x
            meanY += p.y
        }
        meanX /= points.size
        meanY /= points.size
        var cxx = 0.0
        var cyy = 0.0
        var cxy = 0.0
        for (p in points) {
            val dx = p.x - meanX
            val dy = p.y - meanY
            cxx += dx * dx
            cyy += dy * dy
            cxy += dx * dy
        }
        val theta = 0.5 * atan2(2.0 * cxy, cxx - cyy)
        val cosT = cos(theta).toFloat()
        val sinT = sin(theta).toFloat()
        var minU = Float.MAX_VALUE
        var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        for (p in points) {
            val dx = p.x - meanX.toFloat()
            val dy = p.y - meanY.toFloat()
            val u = dx * cosT + dy * sinT
            val v = -dx * sinT + dy * cosT
            if (u < minU) minU = u
            if (u > maxU) maxU = u
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        val ru = (maxU - minU) * 0.5f
        val rv = (maxV - minV) * 0.5f
        if (ru < 14f || rv < 14f) return false
        val cu = (minU + maxU) * 0.5f
        val cv = (minV + maxV) * 0.5f
        var rotSq = 0.0
        for (p in points) {
            val dx = p.x - meanX.toFloat()
            val dy = p.y - meanY.toFloat()
            val u = (dx * cosT + dy * sinT) - cu
            val v = (-dx * sinT + dy * cosT) - cv
            val err = hypot(u / ru, v / rv) - 1f
            rotSq += err * err
        }
        val rotRms = sqrt(rotSq / points.size).toFloat()
        return rotRms <= 0.10f
    }

    fun recognizeTouchPoints(
        source: TouchPointList,
        gridSnap: GridSnapSpec? = null,
    ): Pair<RecognizedKind, TouchPointList>? {
        if (gridSnap != null) {
            val state = recognizeInteractive(source, gridSnap) ?: return null
            return state.kind to buildTouchPoints(state)
        }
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

        // 1. Single-Stroke Arrow detection (shaft + barb or V-head at tip)
        recognizeArrow(trimmed)?.let { return it }

        // 2. Straight Line detection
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

        // 3. Closed Loop detection (Triangle / Rectangle / Square / Circle / Ellipse)
        val maxDim = max(w, h)
        val minDim = min(w, h)
        if (maxDim < 60f || minDim < 36f) return null
        val closeGap = hypot(end.x - start.x, end.y - start.y)
        val maxCloseGap = max(60f, maxDim * 0.34f)
        if (closeGap > maxCloseGap) return null
        if (pathLen < 1.28f * (w + h)) return null

        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        val rx = w / 2f
        val ry = h / 2f
        val minR = min(rx, ry).coerceAtLeast(1f)

        // Check quadrant coverage around bbox center (right triangles visit 3 quadrants; rects/ellipses visit all 4)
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

        val visitedQuadrants = Integer.bitCount(qMask)
        if (visitedQuadrants < 3) return null

        val ellipseRms = sqrt(sumEllipseSq / trimmed.size).toFloat()
        val rectRms = sqrt(sumRectSq / trimmed.size).toFloat()
        val cornersVisited = cornerMinDist.count { it <= minR * 0.30f }
        val allFourEdgesCovered = edgeHitCounts.all { it >= max(2, trimmed.size / 25) }

        val isRectCandidate = visitedQuadrants == 4 && allFourEdgesCovered && cornersVisited >= 3 && rectRms <= 0.22f
        val isEllipseCandidate = visitedQuadrants == 4 && ellipseRms <= 0.24f

        // Evaluate Triangle fit on closed 3-vertex polygon
        val triMatch = evaluateTriangleCandidate(trimmed, maxDim, minR, edgeBand)
        if (triMatch != null) {
            val (triRms, triVerts) = triMatch
            val beatsRect = !isRectCandidate || (triRms < rectRms - 0.03f && !(cornersVisited == 4 && rectRms <= 0.16f))
            val beatsEllipse = !isEllipseCandidate || triRms < ellipseRms - 0.03f
            if (beatsRect && beatsEllipse) {
                val snappedVerts = snapTriangleEdges(triVerts)
                return RecognitionResult(
                    kind = RecognizedKind.TRIANGLE,
                    points = sampleTriangle(snappedVerts[0], snappedVerts[1], snappedVerts[2]),
                    triangleVertices = snappedVerts,
                )
            }
        }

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

    private fun recognizeArrow(trimmed: List<Pt>): RecognitionResult? {
        if (trimmed.size < 8) return null
        val start = trimmed.first()
        val end = trimmed.last()

        // Find the straight shaft prefix 0..shaftEndIdx before the pen bends to draw the arrowhead.
        // Stop immediately once the stroke turns sharply away from the established shaft direction
        // so right-angle L-corners never overshoot past the corner vertex.
        var shaftEndIdx = -1
        var prefixLen = 0f
        for (k in 1..trimmed.lastIndex - 2) {
            prefixLen += hypot(trimmed[k].x - trimmed[k - 1].x, trimmed[k].y - trimmed[k - 1].y)
            if (k < 4) continue
            val chordK = hypot(trimmed[k].x - start.x, trimmed[k].y - start.y)
            if (chordK < 50f) continue
            // If we already have a straight shaft established, stop as soon as local step bends > 50°
            if (shaftEndIdx >= 4) {
                val baseEnd = trimmed[shaftEndIdx]
                val baseLen = hypot(baseEnd.x - start.x, baseEnd.y - start.y).coerceAtLeast(1f)
                val bux = (baseEnd.x - start.x) / baseLen
                val buy = (baseEnd.y - start.y) / baseLen
                var lookBack = k - 1
                while (lookBack > 0 && hypot(trimmed[k].x - trimmed[lookBack].x, trimmed[k].y - trimmed[lookBack].y) < 4f) {
                    lookBack--
                }
                val stepDx = trimmed[k].x - trimmed[lookBack].x
                val stepDy = trimmed[k].y - trimmed[lookBack].y
                val stepLen = hypot(stepDx, stepDy)
                if (stepLen >= 4f) {
                    val cosTurn = (stepDx * bux + stepDy * buy) / stepLen
                    if (cosTurn < 0.65f) break
                }
            }
            if (prefixLen > chordK * 1.18f) continue
            var maxDev = 0f
            for (j in 1 until k) {
                val d = pointToSegmentDistance(trimmed[j].x, trimmed[j].y, start.x, start.y, trimmed[k].x, trimmed[k].y)
                if (d > maxDev) maxDev = d
            }
            if (maxDev <= max(14f, chordK * 0.075f)) {
                shaftEndIdx = k
            }
        }
        if (shaftEndIdx < max(4, (trimmed.size * 0.25f).toInt())) return null
        if (shaftEndIdx > trimmed.lastIndex - 2) return null

        val shaftEnd = trimmed[shaftEndIdx]
        val shaftChord = hypot(shaftEnd.x - start.x, shaftEnd.y - start.y)
        if (shaftChord < 50f) return null

        val sux = (shaftEnd.x - start.x) / shaftChord
        val suy = (shaftEnd.y - start.y) / shaftChord

        // Identify the true arrow apex (point in shaftEnd..end extending forward along the shaft corridor)
        var trueTip = shaftEnd
        var maxForwardProj = shaftChord + 8f
        val maxTipCorridorLat = max(28f, shaftChord * 0.28f)
        for (i in shaftEndIdx + 1..trimmed.lastIndex) {
            val p = trimmed[i]
            val dx = p.x - start.x
            val dy = p.y - start.y
            val proj = dx * sux + dy * suy
            val lat = abs(dx * (-suy) + dy * sux)
            if (proj > maxForwardProj && lat <= maxTipCorridorLat) {
                maxForwardProj = proj
                trueTip = p
            }
        }

        val arrowLen = hypot(trueTip.x - start.x, trueTip.y - start.y)
        if (arrowLen < 65f) return null
        // Reject closed loops / triangles that return near start
        if (hypot(end.x - start.x, end.y - start.y) < arrowLen * 0.35f) return null

        val aux = (trueTip.x - start.x) / arrowLen
        val auy = (trueTip.y - start.y) / arrowLen

        var headPathLen = 0f
        var maxDistFromTip = 0f
        var maxDistPt = trueTip
        var minFwdFromTip = 0f
        var minSignedLat = 0f
        var maxSignedLat = 0f
        var maxAbsLat = 0f
        var leftSideBack = false
        var rightSideBack = false

        for (i in shaftEndIdx + 1 until trimmed.size) {
            val prev = trimmed[i - 1]
            val p = trimmed[i]
            headPathLen += hypot(p.x - prev.x, p.y - prev.y)
            val vx = p.x - trueTip.x
            val vy = p.y - trueTip.y
            val dist = hypot(vx, vy)
            if (dist > maxDistFromTip) {
                maxDistFromTip = dist
                maxDistPt = p
            }
            val fwd = vx * aux + vy * auy
            if (fwd < minFwdFromTip) minFwdFromTip = fwd
            val signedLat = vx * (-auy) + vy * aux
            if (signedLat < minSignedLat) minSignedLat = signedLat
            if (signedLat > maxSignedLat) maxSignedLat = signedLat
            val absLat = abs(signedLat)
            if (absLat > maxAbsLat) maxAbsLat = absLat
            if (signedLat >= 7f && fwd <= -6f) leftSideBack = true
            if (signedLat <= -7f && fwd <= -6f) rightSideBack = true
        }

        if (headPathLen < 18f || headPathLen > arrowLen * 1.50f) return null
        if (maxDistFromTip < 15f || maxDistFromTip > arrowLen * 0.58f) return null
        if (minFwdFromTip > -10f) return null
        if (maxAbsLat < 8f) return null

        val hasBilateralWings = leftSideBack && rightSideBack &&
            minSignedLat <= -8f && maxSignedLat >= 8f

        if (!hasBilateralWings) {
            // Single-barb arrow: verify acute barb angle relative to -arrowAxis (rejects 90° L-corners & retraces)
            val bvx = maxDistPt.x - trueTip.x
            val bvy = maxDistPt.y - trueTip.y
            val backwardComp = -(bvx * aux + bvy * auy)
            val lateralComp = abs(bvx * (-auy) + bvy * aux)
            if (backwardComp <= 6f) return null
            val barbAngleDeg = Math.toDegrees(atan2(lateralComp.toDouble(), backwardComp.toDouble()))
            if (barbAngleDeg < 12.0 || barbAngleDeg > 76.0) return null
        }

        var x1 = start.x
        var y1 = start.y
        var x2 = trueTip.x
        var y2 = trueTip.y
        val absAngle = abs(Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())))
        if (absAngle <= 6.0 || abs(absAngle - 180.0) <= 6.0) {
            val midY = (y1 + y2) * 0.5f
            y1 = midY
            y2 = midY
        } else if (abs(absAngle - 90.0) <= 6.0) {
            val midX = (x1 + x2) * 0.5f
            x1 = midX
            x2 = midX
        }
        return RecognitionResult(
            kind = RecognizedKind.ARROW,
            points = sampleArrow(x1, y1, x2, y2),
            arrowTip = Pt(x2, y2),
        )
    }

    private fun evaluateTriangleCandidate(
        trimmed: List<Pt>,
        maxDim: Float,
        minR: Float,
        edgeBand: Float,
    ): Pair<Float, List<Pt>>? {
        if (trimmed.size < 9) return null
        var sumX = 0f
        var sumY = 0f
        for (p in trimmed) {
            sumX += p.x
            sumY += p.y
        }
        val meanX = sumX / trimmed.size
        val meanY = sumY / trimmed.size

        // Vertex 0: farthest from centroid
        var v0 = trimmed[0]
        var maxD0 = -1f
        for (p in trimmed) {
            val d = hypot(p.x - meanX, p.y - meanY)
            if (d > maxD0) {
                maxD0 = d
                v0 = p
            }
        }
        // Vertex 1: farthest from v0
        var v1 = trimmed[0]
        var maxD1 = -1f
        for (p in trimmed) {
            val d = hypot(p.x - v0.x, p.y - v0.y)
            if (d > maxD1) {
                maxD1 = d
                v1 = p
            }
        }
        // Vertex 2: maximizes triangle area with v0-v1
        var v2 = trimmed[0]
        var maxArea2 = -1f
        val ax = v1.x - v0.x
        val ay = v1.y - v0.y
        for (p in trimmed) {
            val area2 = abs(ax * (p.y - v0.y) - ay * (p.x - v0.x))
            if (area2 > maxArea2) {
                maxArea2 = area2
                v2 = p
            }
        }

        val minEdgeLen = max(36f, maxDim * 0.24f)
        val e01 = hypot(v1.x - v0.x, v1.y - v0.y)
        val e12 = hypot(v2.x - v1.x, v2.y - v1.y)
        val e20 = hypot(v0.x - v2.x, v0.y - v2.y)
        if (e01 < minEdgeLen || e12 < minEdgeLen || e20 < minEdgeLen) return null

        // Check interior angles (reject degenerate needles / straight lines)
        fun angleDegAt(p: Pt, a: Pt, b: Pt): Double {
            val ux = a.x - p.x
            val uy = a.y - p.y
            val vx = b.x - p.x
            val vy = b.y - p.y
            val denom = hypot(ux, uy) * hypot(vx, vy)
            if (denom <= 1e-4f) return 0.0
            val cosVal = ((ux * vx + uy * vy) / denom).toDouble().coerceIn(-1.0, 1.0)
            return Math.toDegrees(kotlin.math.acos(cosVal))
        }
        val a0 = angleDegAt(v0, v1, v2)
        val a1 = angleDegAt(v1, v0, v2)
        val a2 = angleDegAt(v2, v0, v1)
        if (a0 < 18.0 || a0 > 142.0 || a1 < 18.0 || a1 > 142.0 || a2 < 18.0 || a2 > 142.0) return null

        var sumTriSq = 0.0
        val edgeHits = IntArray(3)
        for (p in trimmed) {
            val d0 = pointToSegmentDistance(p.x, p.y, v0.x, v0.y, v1.x, v1.y)
            val d1 = pointToSegmentDistance(p.x, p.y, v1.x, v1.y, v2.x, v2.y)
            val d2 = pointToSegmentDistance(p.x, p.y, v2.x, v2.y, v0.x, v0.y)
            val best = min(d0, min(d1, d2))
            val err = (best / minR).toDouble()
            sumTriSq += err * err
            if (d0 <= edgeBand) edgeHits[0]++
            if (d1 <= edgeBand) edgeHits[1]++
            if (d2 <= edgeBand) edgeHits[2]++
        }
        val minHits = max(2, trimmed.size / 25)
        if (edgeHits.any { it < minHits }) return null

        val triRms = sqrt(sumTriSq / trimmed.size).toFloat()
        if (triRms > 0.19f) return null
        return triRms to listOf(v0, v1, v2)
    }

    private fun snapTriangleEdges(verts: List<Pt>): List<Pt> {
        val m = verts.toMutableList()
        val pairs = arrayOf(0 to 1, 1 to 2, 2 to 0)
        for ((i, j) in pairs) {
            val a = m[i]
            val b = m[j]
            val absAngle = abs(Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())))
            if (absAngle <= 5.0 || abs(absAngle - 180.0) <= 5.0) {
                val midY = (a.y + b.y) * 0.5f
                m[i] = Pt(a.x, midY)
                m[j] = Pt(b.x, midY)
            } else if (abs(absAngle - 90.0) <= 5.0) {
                val midX = (a.x + b.x) * 0.5f
                m[i] = Pt(midX, a.y)
                m[j] = Pt(midX, b.y)
            }
        }
        return m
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

    private fun sampleArrow(x1: Float, y1: Float, x2: Float, y2: Float): List<Pt> {
        val (leftWing, rightWing) = computeArrowWings(x1, y1, x2, y2)
        val out = mutableListOf<Pt>()
        fun addSeg(ax: Float, ay: Float, bx: Float, by: Float, includeFirst: Boolean, minSteps: Int) {
            val len = hypot(bx - ax, by - ay)
            val steps = (len / 6f).toInt().coerceIn(minSteps, 140)
            val startIdx = if (includeFirst) 0 else 1
            for (i in startIdx..steps) {
                val t = i.toFloat() / steps.toFloat()
                out += Pt(ax + (bx - ax) * t, ay + (by - ay) * t)
            }
        }
        addSeg(x1, y1, x2, y2, includeFirst = true, minSteps = 12)
        addSeg(x2, y2, leftWing.x, leftWing.y, includeFirst = false, minSteps = 6)
        addSeg(leftWing.x, leftWing.y, x2, y2, includeFirst = false, minSteps = 6)
        addSeg(x2, y2, rightWing.x, rightWing.y, includeFirst = false, minSteps = 6)
        return out
    }

    private fun sampleTriangle(v0: Pt, v1: Pt, v2: Pt): List<Pt> {
        val out = mutableListOf<Pt>()
        fun addSeg(a: Pt, b: Pt, includeFirst: Boolean) {
            val len = hypot(b.x - a.x, b.y - a.y)
            val steps = (len / 8f).toInt().coerceIn(8, 64)
            val startIdx = if (includeFirst) 0 else 1
            for (i in startIdx..steps) {
                val f = i.toFloat() / steps.toFloat()
                out += Pt(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
            }
        }
        addSeg(v0, v1, includeFirst = true)
        addSeg(v1, v2, includeFirst = false)
        addSeg(v2, v0, includeFirst = false)
        return out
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
