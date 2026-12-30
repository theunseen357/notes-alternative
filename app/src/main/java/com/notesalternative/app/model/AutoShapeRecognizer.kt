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
 * recognizes Straight Line, Arrow (filled head), Curved Arrow (filled head), Arc/Parabola,
 * First-Quadrant Coordinate Axes (L-axes with filled heads), Triangle, Square, Rectangle,
 * Circle, Ellipse, and periodic Sine/Cosine Waves.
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
        SINE_WAVE,
        ARC,
        CURVED_ARROW,
        COORDINATE_AXES,
    }

    data class ArrowHeadGeometry(
        val tip: Pt,
        val baseCenter: Pt,
        val leftWing: Pt,
        val rightWing: Pt,
    )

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
        val waveStartX: Float = 0f,
        val waveEndX: Float = 0f,
        val waveBaselineY: Float = 0f,
        val waveAmplitude: Float = 0f,
        val wavePeriodPx: Float = 0f,
        val wavePhaseRad: Float = 0f,
        val waveCycles: Float = 0f,
        val arcControlPt: Pt? = null,
        val axesOrigin: Pt? = null,
        val axesXLen: Float = 0f,
        val axesYLen: Float = 0f,
        val axesEndedOnY: Boolean = false,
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
        val wavePhaseRad: Float = 0f,
        val waveCycles: Float = 0f,
        val waveInitialTipY: Float = Float.NaN,
        val arcCtrlUFrac: Float = 0.5f,
        val arcCtrlBowRatio: Float = 0f,
        val axesEndedOnY: Boolean = false,
        val axesNegXLen: Float = 0f,
        val axesNegYLen: Float = 0f,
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
        } else if (recognized.kind == RecognizedKind.SINE_WAVE) {
            var startX = recognized.waveStartX
            var baselineY = recognized.waveBaselineY
            var amplitude = recognized.waveAmplitude.coerceAtLeast(18f)
            var periodPx = recognized.wavePeriodPx.coerceAtLeast(60f)
            val cycles = recognized.waveCycles.coerceAtLeast(0.5f)
            val dir = if (recognized.waveEndX >= recognized.waveStartX) 1f else -1f
            var endX = recognized.waveEndX

            if (gridSnap != null) {
                startX = gridSnap.snapX(startX)
                baselineY = gridSnap.snapY(baselineY)
                if (gridSnap.stepY > 0f) {
                    amplitude = snapWaveAmplitudeToGrid(amplitude, gridSnap.stepY)
                }
                if (gridSnap.stepX > 0f) {
                    // Even multiples of stepX place every half-cycle on exact vertical grid lines
                    // (and multiples of 4*stepX place every quarter-cycle peak on grid intersections).
                    val twoStep = gridSnap.stepX * 2f
                    periodPx = (round(periodPx / twoStep).coerceAtLeast(1f) * twoStep)
                }
                val candidateEndX = (startX + dir * cycles * periodPx).coerceIn(gridSnap.minX, gridSnap.maxX)
                if (abs(candidateEndX - startX) >= periodPx * 0.5f) {
                    endX = candidateEndX
                }
            }

            val finalCycles = (abs(endX - startX) / periodPx).coerceAtLeast(0.5f)
            val endY = evaluateWaveY(
                baselineY = baselineY,
                amplitude = amplitude,
                periodPx = periodPx,
                phaseRad = recognized.wavePhaseRad,
                u = abs(endX - startX),
            )
            InteractiveShapeState(
                kind = RecognizedKind.SINE_WAVE,
                anchorX = startX,
                anchorY = baselineY,
                endX = endX,
                endY = endY,
                rx = periodPx,
                ry = amplitude,
                baseRx = periodPx,
                baseRy = amplitude,
                initialTipDist = abs(endX - startX).coerceAtLeast(48f),
                snapOrientation = SnapOrientation.HORIZONTAL,
                medianPressure = medianPressure,
                baseSize = baseSize,
                baseTimestamp = baseTs,
                wavePhaseRad = recognized.wavePhaseRad,
                waveCycles = finalCycles,
                waveInitialTipY = lastTip.y,
            )
        } else if (recognized.kind == RecognizedKind.ARC || recognized.kind == RecognizedKind.CURVED_ARROW) {
            val rawFirst = recognized.points.first()
            val rawEnd = if (recognized.kind == RecognizedKind.CURVED_ARROW) {
                recognized.arrowTip ?: recognized.points.last()
            } else {
                recognized.points.last()
            }
            val rawCtrl = recognized.arcControlPt ?: Pt(
                (rawFirst.x + rawEnd.x) * 0.5f,
                (rawFirst.y + rawEnd.y) * 0.5f,
            )
            val rawChord = hypot(rawEnd.x - rawFirst.x, rawEnd.y - rawFirst.y).coerceAtLeast(1f)
            val ux = (rawEnd.x - rawFirst.x) / rawChord
            val uy = (rawEnd.y - rawFirst.y) / rawChord
            val dxC = rawCtrl.x - rawFirst.x
            val dyC = rawCtrl.y - rawFirst.y
            val uFrac = ((dxC * ux + dyC * uy) / rawChord).coerceIn(0.12f, 0.88f)
            val bowRatio = ((dxC * (-uy) + dyC * ux) / rawChord).coerceIn(-3.5f, 3.5f)

            val first = gridSnap?.snapPoint(rawFirst) ?: rawFirst
            var endPt = gridSnap?.snapPoint(rawEnd) ?: rawEnd
            if (hypot(endPt.x - first.x, endPt.y - first.y) < 24f) {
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
                arcCtrlUFrac = uFrac,
                arcCtrlBowRatio = bowRatio,
            )
        } else if (recognized.kind == RecognizedKind.COORDINATE_AXES) {
            val rawOrigin = recognized.axesOrigin ?: Pt(recognized.points.first().x, recognized.points.last().y)
            var ox = rawOrigin.x
            var oy = rawOrigin.y
            var xEnd = ox + recognized.axesXLen.coerceAtLeast(75f)
            var yTop = oy - recognized.axesYLen.coerceAtLeast(75f)
            if (gridSnap != null) {
                ox = gridSnap.snapX(ox)
                oy = gridSnap.snapY(oy)
                val sxEnd = gridSnap.snapX(xEnd)
                val syTop = gridSnap.snapY(yTop)
                if (sxEnd - ox >= max(48f, gridSnap.stepX)) xEnd = sxEnd
                if (oy - syTop >= max(48f, gridSnap.stepY)) yTop = syTop
            }
            val xLen = (xEnd - ox).coerceAtLeast(60f)
            val yLen = (oy - yTop).coerceAtLeast(60f)
            val (negXLen, negYLen) = resolveCoordinateAxesNegativeArms(ox, oy, xLen, yLen, gridSnap)
            InteractiveShapeState(
                kind = RecognizedKind.COORDINATE_AXES,
                anchorX = ox,
                anchorY = oy,
                endX = ox + xLen,
                endY = oy - yLen,
                rx = xLen,
                ry = yLen,
                baseRx = xLen,
                baseRy = yLen,
                initialTipDist = hypot(xLen, yLen).coerceAtLeast(48f),
                snapOrientation = SnapOrientation.NONE,
                medianPressure = medianPressure,
                baseSize = baseSize,
                baseTimestamp = baseTs,
                axesEndedOnY = recognized.axesEndedOnY,
                axesNegXLen = negXLen,
                axesNegYLen = negYLen,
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

            RecognizedKind.SINE_WAVE -> {
                val periodPx = state.baseRx.coerceAtLeast(60f)
                val rawDx = tipX - state.anchorX
                val fallbackDir = if (state.endX >= state.anchorX) 1f else -1f
                val dir = if (abs(rawDx) >= 12f) {
                    if (rawDx >= 0f) 1f else -1f
                } else {
                    fallbackDir
                }
                val rawSpan = abs(rawDx).coerceAtLeast(periodPx * 0.5f)
                val rawCycles = (rawSpan / periodPx).coerceIn(0.5f, 12.0f)
                val nearestQuarter = (round(rawCycles * 4f) / 4f).coerceAtLeast(0.5f)
                val snappedCycles = if (gridSnap != null || abs(rawCycles - nearestQuarter) <= 0.08f) {
                    nearestQuarter
                } else {
                    rawCycles
                }
                var endX = state.anchorX + dir * snappedCycles * periodPx
                if (gridSnap != null) {
                    endX = endX.coerceIn(gridSnap.minX, gridSnap.maxX)
                }
                val finalCycles = (abs(endX - state.anchorX) / periodPx).coerceAtLeast(0.5f)

                // Vertical drag adjusts amplitude smoothly outside a +/- 28 px deadzone around
                // the initial hold point so horizontal cycle extension keeps amplitude rock-steady.
                val baseAmp = state.baseRy.coerceAtLeast(18f)
                val startTipY = if (state.waveInitialTipY.isFinite()) state.waveInitialTipY else state.endY
                val growDownward = startTipY > state.anchorY + baseAmp * 0.40f
                val signedDeltaY = if (growDownward) (tipY - startTipY) else (startTipY - tipY)
                val deadzone = 28f
                val adjustedAmp = when {
                    signedDeltaY > deadzone -> baseAmp + (signedDeltaY - deadzone)
                    signedDeltaY < -deadzone -> baseAmp + (signedDeltaY + deadzone)
                    else -> baseAmp
                }.coerceIn(18f, 420f)
                val finalAmp = if (gridSnap != null && gridSnap.stepY > 0f) {
                    snapWaveAmplitudeToGrid(adjustedAmp, gridSnap.stepY)
                } else {
                    adjustedAmp
                }
                val endY = evaluateWaveY(
                    baselineY = state.anchorY,
                    amplitude = finalAmp,
                    periodPx = periodPx,
                    phaseRad = state.wavePhaseRad,
                    u = abs(endX - state.anchorX),
                )
                state.copy(
                    endX = endX,
                    endY = endY,
                    rx = periodPx,
                    ry = finalAmp,
                    waveCycles = finalCycles,
                )
            }

            RecognizedKind.ARC,
            RecognizedKind.CURVED_ARROW,
            -> {
                if (gridSnap != null) {
                    var sx = gridSnap.snapX(tipX)
                    var sy = gridSnap.snapY(tipY)
                    val len = hypot(sx - state.anchorX, sy - state.anchorY)
                    val snap = if (len >= 20f) {
                        detectLineSnapOrientation(state.anchorX, state.anchorY, sx, sy, 4.5)
                    } else {
                        SnapOrientation.NONE
                    }
                    if (snap == SnapOrientation.VERTICAL && gridSnap.stepX <= 0f) sx = state.anchorX
                    if (snap == SnapOrientation.HORIZONTAL && gridSnap.stepY <= 0f) sy = state.anchorY
                    state.copy(endX = sx, endY = sy, snapOrientation = snap)
                } else {
                    val len = hypot(tipX - state.anchorX, tipY - state.anchorY)
                    val snap = if (len >= 20f) {
                        detectLineSnapOrientation(state.anchorX, state.anchorY, tipX, tipY, 4.5)
                    } else {
                        SnapOrientation.NONE
                    }
                    val endX = if (snap == SnapOrientation.VERTICAL) state.anchorX else tipX
                    val endY = if (snap == SnapOrientation.HORIZONTAL) state.anchorY else tipY
                    state.copy(endX = endX, endY = endY, snapOrientation = snap)
                }
            }

            RecognizedKind.COORDINATE_AXES -> {
                val ox = state.anchorX
                val oy = state.anchorY
                val minLenX = if (gridSnap != null && gridSnap.stepX > 0f) max(56f, gridSnap.stepX * 2f) else 60f
                val minLenY = if (gridSnap != null && gridSnap.stepY > 0f) max(56f, gridSnap.stepY * 2f) else 60f
                val deadzone = 24f

                var xLen: Float
                var yLen: Float
                if (state.axesEndedOnY) {
                    // Stylus ended at Y-axis tip: vertical drag directly adjusts Y-axis height,
                    // horizontal drag past +/-24 px from X=ox adjusts X-axis width.
                    val rawYTop = gridSnap?.snapY(tipY) ?: tipY
                    yLen = (oy - rawYTop).coerceAtLeast(minLenY)
                    val dxFromAxis = tipX - ox
                    val rawXLen = when {
                        dxFromAxis > deadzone -> state.baseRx + (dxFromAxis - deadzone)
                        dxFromAxis < -deadzone -> state.baseRx + (dxFromAxis + deadzone)
                        else -> state.baseRx
                    }
                    val targetX = gridSnap?.snapX(ox + rawXLen) ?: (ox + rawXLen)
                    xLen = (targetX - ox).coerceAtLeast(minLenX)
                } else {
                    // Stylus ended at X-axis tip: horizontal drag directly adjusts X-axis width,
                    // vertical drag past +/-24 px from Y=oy adjusts Y-axis height.
                    val rawXEnd = gridSnap?.snapX(tipX) ?: tipX
                    xLen = (rawXEnd - ox).coerceAtLeast(minLenX)
                    val dyUpFromAxis = oy - tipY
                    val rawYLen = when {
                        dyUpFromAxis > deadzone -> state.baseRy + (dyUpFromAxis - deadzone)
                        dyUpFromAxis < -deadzone -> state.baseRy + (dyUpFromAxis + deadzone)
                        else -> state.baseRy
                    }
                    val targetY = gridSnap?.snapY(oy - rawYLen) ?: (oy - rawYLen)
                    yLen = (oy - targetY).coerceAtLeast(minLenY)
                }
                val (negXLen, negYLen) = resolveCoordinateAxesNegativeArms(ox, oy, xLen, yLen, gridSnap)
                state.copy(
                    endX = ox + xLen,
                    endY = oy - yLen,
                    rx = xLen,
                    ry = yLen,
                    axesNegXLen = negXLen,
                    axesNegYLen = negYLen,
                )
            }
        }
    }

    const val FIXED_ARROW_HEAD_LEN_PX = 30f
    private const val ARROW_HEAD_HALF_WIDTH_RATIO = 0.42f

    fun computeArrowHead(
        dirX: Float,
        dirY: Float,
        tipX: Float,
        tipY: Float,
        refLen: Float,
        maxHeadLen: Float = FIXED_ARROW_HEAD_LEN_PX,
    ): ArrowHeadGeometry {
        val norm = hypot(dirX, dirY).coerceAtLeast(1e-4f)
        val ux = dirX / norm
        val uy = dirY / norm
        // Keep arrowhead a crisp constant size regardless of shaft length (just like stroke width),
        // only scaling down on ultra-short (< 85 px) stubs so the head never exceeds the shaft.
        val headLen = min(FIXED_ARROW_HEAD_LEN_PX, (refLen * 0.35f).coerceAtLeast(14f))
            .coerceAtMost(maxHeadLen)
        val halfW = headLen * ARROW_HEAD_HALF_WIDTH_RATIO
        val bx = tipX - ux * headLen
        val by = tipY - uy * headLen
        val nx = -uy
        val ny = ux
        return ArrowHeadGeometry(
            tip = Pt(tipX, tipY),
            baseCenter = Pt(bx, by),
            leftWing = Pt(bx + nx * halfW, by + ny * halfW),
            rightWing = Pt(bx - nx * halfW, by - ny * halfW),
        )
    }

    fun computeArrowHead(x1: Float, y1: Float, x2: Float, y2: Float): ArrowHeadGeometry {
        val len = hypot(x2 - x1, y2 - y1).coerceAtLeast(1f)
        return computeArrowHead(x2 - x1, y2 - y1, x2, y2, len)
    }

    fun computeArrowWings(x1: Float, y1: Float, x2: Float, y2: Float): Pair<Pt, Pt> {
        val head = computeArrowHead(x1, y1, x2, y2)
        return head.leftWing to head.rightWing
    }

    fun resolveArcControlPoint(state: InteractiveShapeState): Pt {
        val dx = state.endX - state.anchorX
        val dy = state.endY - state.anchorY
        val chord = hypot(dx, dy).coerceAtLeast(1f)
        val ux = dx / chord
        val uy = dy / chord
        val nx = -uy
        val ny = ux
        return Pt(
            state.anchorX + dx * state.arcCtrlUFrac + nx * (chord * state.arcCtrlBowRatio),
            state.anchorY + dy * state.arcCtrlUFrac + ny * (chord * state.arcCtrlBowRatio),
        )
    }

    fun computeCurvedArrowHead(p0: Pt, pc: Pt, p1: Pt): ArrowHeadGeometry {
        val approxLen = approximateQuadBezierLength(p0, pc, p1)
        val rawDx = p1.x - pc.x
        val rawDy = p1.y - pc.y
        val dirX = if (hypot(rawDx, rawDy) >= 4f) rawDx else (p1.x - p0.x)
        val dirY = if (hypot(rawDx, rawDy) >= 4f) rawDy else (p1.y - p0.y)
        return computeArrowHead(dirX, dirY, p1.x, p1.y, approxLen)
    }

    fun computeCurvedArrowHead(state: InteractiveShapeState): ArrowHeadGeometry {
        val p0 = Pt(state.anchorX, state.anchorY)
        val p1 = Pt(state.endX, state.endY)
        val pc = resolveArcControlPoint(state)
        return computeCurvedArrowHead(p0, pc, p1)
    }

    fun computeCoordinateAxesHeads(state: InteractiveShapeState): Pair<ArrowHeadGeometry, ArrowHeadGeometry> {
        val ox = state.anchorX
        val oy = state.anchorY
        val yHead = computeArrowHead(0f, -1f, ox, oy - state.ry, state.ry.coerceAtLeast(24f))
        val xHead = computeArrowHead(1f, 0f, ox + state.rx, oy, state.rx.coerceAtLeast(24f))
        return yHead to xHead
    }

    fun resolveCoordinateAxesNegativeArms(
        ox: Float,
        oy: Float,
        xPosLen: Float,
        yPosLen: Float,
        gridSnap: GridSnapSpec? = null,
    ): Pair<Float, Float> {
        val minLeftX = gridSnap?.minX ?: 24f
        val availLeft = (ox - minLeftX).coerceAtLeast(48f)
        var negX = min(xPosLen, availLeft)
        if (gridSnap != null && gridSnap.stepX > 0f) {
            val snappedLeft = gridSnap.snapX(ox - negX)
            val snappedNegX = ox - snappedLeft
            if (snappedNegX >= max(40f, gridSnap.stepX)) {
                negX = snappedNegX
            }
        }
        var negY = yPosLen
        if (gridSnap != null && gridSnap.repeatPageHeight <= 0f) {
            val availDown = (gridSnap.maxY - oy).coerceAtLeast(48f)
            negY = min(yPosLen, availDown)
            if (gridSnap.stepY > 0f) {
                val snappedBottom = gridSnap.snapY(oy + negY)
                val snappedNegY = snappedBottom - oy
                if (snappedNegY >= max(40f, gridSnap.stepY)) {
                    negY = snappedNegY
                }
            }
        }
        return negX to negY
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
            RecognizedKind.SINE_WAVE -> sampleWave(state)
            RecognizedKind.ARC -> sampleQuadBezier(
                Pt(state.anchorX, state.anchorY),
                resolveArcControlPoint(state),
                Pt(state.endX, state.endY),
            )
            RecognizedKind.CURVED_ARROW -> sampleCurvedArrow(
                Pt(state.anchorX, state.anchorY),
                resolveArcControlPoint(state),
                Pt(state.endX, state.endY),
            )
            RecognizedKind.COORDINATE_AXES -> {
                val negX = if (state.axesNegXLen > 0f) state.axesNegXLen else state.rx
                val negY = if (state.axesNegYLen > 0f) state.axesNegYLen else state.ry
                sampleCoordinateAxes(
                    state.anchorX,
                    state.anchorY,
                    state.rx,
                    state.ry,
                    negX,
                    negY,
                )
            }
        }
        val out = TouchPointList()
        pts.forEachIndexed { idx, p ->
            out.add(TouchPoint(p.x, p.y, state.medianPressure, state.baseSize, state.baseTimestamp + idx * 4L))
        }
        return out
    }

    fun sampleWave(state: InteractiveShapeState): List<Pt> = sampleWave(
        startX = state.anchorX,
        endX = state.endX,
        baselineY = state.anchorY,
        amplitude = state.ry,
        periodPx = state.rx,
        phaseRad = state.wavePhaseRad,
    )

    private fun evaluateWaveY(
        baselineY: Float,
        amplitude: Float,
        periodPx: Float,
        phaseRad: Float,
        u: Float,
    ): Float {
        val omega = (2.0 * PI) / periodPx.coerceAtLeast(1f).toDouble()
        // Android +Y points downward, so subtracting sin() makes +sin(x) rise upward first.
        return baselineY - (amplitude * sin(omega * u.toDouble() + phaseRad.toDouble())).toFloat()
    }

    private fun snapWaveAmplitudeToGrid(rawAmplitude: Float, stepY: Float): Float {
        val halfStep = (stepY * 0.5f).coerceAtLeast(18f)
        return if (rawAmplitude < stepY * 0.75f) {
            halfStep
        } else {
            (round(rawAmplitude / stepY).coerceAtLeast(1f) * stepY).coerceIn(18f, 420f)
        }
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

    data class WaveAxisGuide(
        val start: Pt,
        val end: Pt,
        val center: Pt,
    )

    /**
     * Fast pure-geometry detector identifying whether a stroke's points form a clean sine/cosine
     * wave (from 0.5 up to 12 cycles, including waves stretched, flipped, or rotated in Lasso)
     * and returning its exact mathematical midline axis in page space so Lasso can display the
     * horizontal/rotated dashed centerline + center dot while positioning it.
     */
    fun detectWaveAxisGuide(points: List<Pt>): WaveAxisGuide? {
        if (points.size < 24) return null

        // 1. Fast path: horizontal wave (covers unrotated & edge-stretched sine/cosine waves)
        detectHorizontalWaveAxis(points)?.let { (minX, maxX, baselineY) ->
            return WaveAxisGuide(
                start = Pt(minX, baselineY),
                end = Pt(maxX, baselineY),
                center = Pt((minX + maxX) * 0.5f, baselineY),
            )
        }

        // 2. Rotated wave fallback (handles waves rotated in Lasso by arbitrary angles including 90 deg)
        var meanX = 0.0
        var meanY = 0.0
        for (p in points) {
            meanX += p.x.toDouble()
            meanY += p.y.toDouble()
        }
        meanX /= points.size.toDouble()
        meanY /= points.size.toDouble()
        var cxx = 0.0
        var cyy = 0.0
        var cxy = 0.0
        for (p in points) {
            val dx = p.x.toDouble() - meanX
            val dy = p.y.toDouble() - meanY
            cxx += dx * dx
            cyy += dy * dy
            cxy += dx * dy
        }
        val candAngles = doubleArrayOf(
            atan2((points.last().y - points.first().y).toDouble(), (points.last().x - points.first().x).toDouble()),
            0.5 * atan2(2.0 * cxy, cxx - cyy),
        )
        val cx = meanX.toFloat()
        val cy = meanY.toFloat()
        for (theta in candAngles) {
            val absDeg = abs(Math.toDegrees(theta))
            if (absDeg <= 4.0 || abs(absDeg - 180.0) <= 4.0) continue
            val cosT = cos(theta).toFloat()
            val sinT = sin(theta).toFloat()
            val rotated = ArrayList<Pt>(points.size)
            for (p in points) {
                val dx = p.x - cx
                val dy = p.y - cy
                rotated.add(Pt(dx * cosT + dy * sinT, -dx * sinT + dy * cosT))
            }
            val local = detectHorizontalWaveAxis(rotated)
            if (local != null) {
                val (minU, maxU, baseV) = local
                val midU = (minU + maxU) * 0.5f
                fun unrotate(u: Float, v: Float): Pt = Pt(
                    cx + u * cosT - v * sinT,
                    cy + u * sinT + v * cosT,
                )
                return WaveAxisGuide(
                    start = unrotate(minU, baseV),
                    end = unrotate(maxU, baseV),
                    center = unrotate(midU, baseV),
                )
            }
        }
        return null
    }

    private fun detectHorizontalWaveAxis(points: List<Pt>): Triple<Float, Float, Float>? {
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
        if (w < 48f || h < 16f) return null

        val start = points.first()
        val end = points.last()
        val rawDx = end.x - start.x
        val spanX = abs(rawDx)
        if (spanX < w * 0.94f) return null

        val dir = if (rawDx >= 0f) 1f else -1f
        var forwardX = 0f
        var backwardX = 0f
        for (i in 1 until points.size) {
            val stepX = (points[i].x - points[i - 1].x) * dir
            if (stepX >= 0f) forwardX += stepX else backwardX += -stepX
        }
        if (forwardX <= 0f || backwardX > forwardX * 0.04f) return null

        val sampled = resampleUniformArcLength(points, 128)
        val n = sampled.size
        val us = FloatArray(n) { i -> ((sampled[i].x - start.x) * dir).coerceIn(0f, spanX) }
        val ys = FloatArray(n) { i -> sampled[i].y }
        val smoothY = smoothWaveY(ys)

        val prominence = max(8f, h * 0.30f)
        val interiorExtrema = countInteriorAlternatingExtrema(
            us,
            smoothY,
            spanX,
            prominence,
            edgeMarginFraction = 0.015f,
        )
        if (interiorExtrema < 1 || interiorExtrema > 26) return null

        var meanY = 0.0
        for (y in ys) meanY += y.toDouble()
        meanY /= n.toDouble()
        var sst = 0.0
        for (y in ys) {
            val d = y.toDouble() - meanY
            sst += d * d
        }
        if (sst <= 1e-3) return null

        var bestCycles = 0.0
        var bestC = 0.0
        var bestA = 0.0
        var bestB = 0.0
        var bestSse = Double.MAX_VALUE

        fun evalCycles(cycles: Double) {
            val omega = (2.0 * PI * cycles) / spanX.toDouble()
            val fit = fitSinusoidLinearLeastSquares(us, ys, omega) ?: return
            if (fit.sse < bestSse) {
                bestSse = fit.sse
                bestCycles = cycles
                bestC = fit.c
                bestA = fit.a
                bestB = fit.b
            }
        }

        val hint = interiorExtrema * 0.5
        val searchLo = (hint - 0.85).coerceAtLeast(0.45)
        val searchHi = (hint + 1.25).coerceAtMost(12.5)
        var cStep = searchLo
        while (cStep <= searchHi + 1e-6) {
            evalCycles(cStep)
            cStep += 0.05
        }
        if (bestSse == Double.MAX_VALUE) return null

        val fineStart = (bestCycles - 0.06).coerceAtLeast(0.45)
        val fineEnd = (bestCycles + 0.06).coerceAtMost(12.6)
        var fStep = fineStart
        while (fStep <= fineEnd + 1e-6) {
            evalCycles(fStep)
            fStep += 0.005
        }

        val baselineY = bestC.toFloat()
        val amplitude = hypot(bestA, bestB).toFloat()
        if (!amplitude.isFinite() || amplitude < 8f) return null
        val rms = sqrt(bestSse / n.toDouble()).toFloat()
        val normRms = rms / amplitude
        val rSquared = 1.0 - (bestSse / sst)
        if (normRms > 0.085f || rSquared < 0.96) return null

        val above = baselineY - minY
        val below = maxY - baselineY
        if (above < amplitude * 0.65f || below < amplitude * 0.65f) return null
        if (above > amplitude * 1.25f || below > amplitude * 1.25f) return null

        if (interiorExtrema == 1) {
            val symmetry = min(above, below) / max(above, below).coerceAtLeast(1f)
            if (symmetry < 0.80f) return null
            val y00 = sampleYAtFraction(us, smoothY, spanX, 0.00f)
            val y12 = sampleYAtFraction(us, smoothY, spanX, 0.12f)
            val y15 = sampleYAtFraction(us, smoothY, spanX, 0.15f)
            val y35 = sampleYAtFraction(us, smoothY, spanX, 0.35f)
            val y65 = sampleYAtFraction(us, smoothY, spanX, 0.65f)
            val y85 = sampleYAtFraction(us, smoothY, spanX, 0.85f)
            val y88 = sampleYAtFraction(us, smoothY, spanX, 0.88f)
            val y100 = sampleYAtFraction(us, smoothY, spanX, 1.00f)
            val startEdgeSlope = abs(y12 - y00) / 0.12f
            val startMidSlope = abs(y35 - y15) / 0.20f
            val endEdgeSlope = abs(y100 - y88) / 0.12f
            val endMidSlope = abs(y85 - y65) / 0.20f
            if (startMidSlope <= 1e-3f || endMidSlope <= 1e-3f) return null
            if (startEdgeSlope > startMidSlope * 0.68f || endEdgeSlope > endMidSlope * 0.68f) return null
        }

        return Triple(minX, maxX, baselineY)
    }

    data class EditableCurve(
        val p0: Pt,
        val pc: Pt,
        val p1: Pt,
        val hasArrowHead: Boolean,
    ) {
        /** Exact point on the quadratic Bezier curve at t = 0.5 (where the Bend Handle sits). */
        val apex: Pt
            get() = Pt(
                0.25f * p0.x + 0.50f * pc.x + 0.25f * p1.x,
                0.25f * p0.y + 0.50f * pc.y + 0.25f * p1.y,
            )
    }

    /**
     * Solves for the exact quadratic Bezier control point Pc such that B(0.5) passes directly
     * through [apex] while endpoints [p0] and [p1] remain pinned in place.
     */
    fun computeControlPointForApex(p0: Pt, p1: Pt, apex: Pt): Pt = Pt(
        2f * apex.x - 0.5f * (p0.x + p1.x),
        2f * apex.y - 0.5f * (p0.y + p1.y),
    )

    /**
     * Detects whether a committed stroke in Lasso is a smooth editable open curve (ARC / parabola)
     * or Curved Arrow (CURVED_ARROW with solid filled arrowhead) so Lasso can display an interactive
     * Bend Handle right at the curve midpoint apex to reshape curvature smoothly at any time.
     */
    fun detectEditableCurve(points: List<Pt>): EditableCurve? {
        if (points.size < 16) return null

        // 1. Check for a Curved Arrow: smooth Bezier shaft entering the 90 deg arrowhead base turn
        detectCommittedCurvedArrow(points)?.let { return it }

        // 2. Check for a plain smooth open curve (ARC / parabola / deep U / inverted-U / exponential)
        val fit = fitSmoothQuadBezier(
            points = points,
            minBowPx = 10f,
            minBowChordRatio = 0.045f,
            maxNormRms = 0.075f,
            maxCornerRatio = 0.85f,
            minChordMaxDimRatio = 0.26f,
            maxPathChordRatio = 4.2f,
            maxBackURatio = 0.22f,
        ) ?: return null
        return EditableCurve(
            p0 = fit.p0,
            pc = fit.pc,
            p1 = fit.p1,
            hasArrowHead = false,
        )
    }

    private fun detectCommittedCurvedArrow(points: List<Pt>): EditableCurve? {
        if (points.size < 36) return null
        val p0 = points.first()
        val p1 = points.last()
        val chord = hypot(p1.x - p0.x, p1.y - p0.y)
        if (chord < 36f) return null

        // Walk forward along the smooth curved shaft until the sharp turn entering the filled arrowhead
        var turnIdx = -1
        for (i in 4 until points.size - 10) {
            var back = i - 1
            while (back > 0 && hypot(points[i].x - points[back].x, points[i].y - points[back].y) < 3f) {
                back--
            }
            var fwd = i + 1
            while (fwd < points.lastIndex && hypot(points[fwd].x - points[i].x, points[fwd].y - points[i].y) < 3f) {
                fwd++
            }
            val inDx = points[i].x - points[back].x
            val inDy = points[i].y - points[back].y
            val outDx = points[fwd].x - points[i].x
            val outDy = points[fwd].y - points[i].y
            val inLen = hypot(inDx, inDy)
            val outLen = hypot(outDx, outDy)
            if (inLen < 2.5f || outLen < 2.5f) continue
            val cosTurn = (inDx * outDx + inDy * outDy) / (inLen * outLen)
            if (cosTurn < 0.35f) {
                turnIdx = i
                break
            }
        }
        if (turnIdx < 12 || points.size - turnIdx < 20) return null

        val shaft = points.subList(0, turnIdx + 1)
        val m = shaft.size
        val cumLen = FloatArray(m)
        for (i in 1 until m) {
            cumLen[i] = cumLen[i - 1] + hypot(shaft[i].x - shaft[i - 1].x, shaft[i].y - shaft[i - 1].y)
        }
        val shaftLen = cumLen[m - 1]
        if (shaftLen < 24f) return null

        val baseEnd = shaft.last()
        val tailGap = hypot(p1.x - baseEnd.x, p1.y - baseEnd.y)
        if (tailGap < 10f || tailGap > max(chord, shaftLen) * 0.55f) return null

        // Verify all tail points belong to a compact arrowhead clustered around p1
        var maxTailDist = 0f
        var sharpHeadTurns = 0
        for (i in turnIdx + 1 until points.size) {
            val d = hypot(points[i].x - p1.x, points[i].y - p1.y)
            if (d > maxTailDist) maxTailDist = d
            if (i in (turnIdx + 2) until points.lastIndex) {
                val ax = points[i].x - points[i - 1].x
                val ay = points[i].y - points[i - 1].y
                val bx = points[i + 1].x - points[i].x
                val by = points[i + 1].y - points[i].y
                val la = hypot(ax, ay)
                val lb = hypot(bx, by)
                if (la >= 1.5f && lb >= 1.5f && (ax * bx + ay * by) / (la * lb) < -0.25f) {
                    sharpHeadTurns++
                }
            }
        }
        if (maxTailDist > max(tailGap * 1.45f, max(chord, shaftLen) * 0.55f)) return null
        if (sharpHeadTurns < 3) return null

        // Fit Pc across the shaft parameterized on [0 .. shaftLen / (shaftLen + tailGap)] toward p1
        val totalApprox = shaftLen + tailGap

        val ts = DoubleArray(m) { i -> (cumLen[i] / totalApprox).toDouble().coerceIn(0.0, 1.0) }
        var pc = Pt((p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
        if (m >= 6) {
            val d0x = -3f * shaft[0].x + 4f * shaft[1].x - shaft[2].x
            val d0y = -3f * shaft[0].y + 4f * shaft[1].y - shaft[2].y
            val d1x = baseEnd.x - p1.x
            val d1y = baseEnd.y - p1.y
            val det = d0x * (-d1y) - d0y * (-d1x)
            if (abs(det) > 1e-3f) {
                val rhsX = p1.x - p0.x
                val rhsY = p1.y - p0.y
                val s = (rhsX * (-d1y) - rhsY * (-d1x)) / det
                val r = (d0x * rhsY - d0y * rhsX) / det
                if (s > 0f && r > 0f) {
                    val ix = p0.x + s * d0x
                    val iy = p0.y + s * d0y
                    if (hypot(ix - (p0.x + p1.x) * 0.5f, iy - (p0.y + p1.y) * 0.5f) <= chord * 3.5f) {
                        pc = Pt(ix, iy)
                        for (i in 1 until m) {
                            repeat(4) { ts[i] = projectPointOnQuadBezierT(p0, pc, p1, shaft[i], ts[i]) }
                        }
                    }
                }
            }
        }
        for (iter in 0 until 14) {
            var sumW2 = 0.0
            var sumWRx = 0.0
            var sumWRy = 0.0
            for (i in 1 until m) {
                val t = ts[i].coerceIn(0.01, 0.99)
                val omt = 1.0 - t
                val w = 2.0 * omt * t
                val remX = shaft[i].x - (omt * omt * p0.x + t * t * p1.x)
                val remY = shaft[i].y - (omt * omt * p0.y + t * t * p1.y)
                sumW2 += w * w
                sumWRx += w * remX
                sumWRy += w * remY
            }
            if (sumW2 <= 1e-6) return null
            val nextPc = Pt((sumWRx / sumW2).toFloat(), (sumWRy / sumW2).toFloat())
            val delta = hypot(nextPc.x - pc.x, nextPc.y - pc.y)
            pc = nextPc
            for (i in 1 until m) {
                ts[i] = projectPointOnQuadBezierT(p0, pc, p1, shaft[i], ts[i])
            }
            if (iter >= 2 && delta < 0.05f) break
        }

        // Verify genuine curvature (reject straight ARROWs!) & tight Bezier fit along shaft
        val ux = (p1.x - p0.x) / chord
        val uy = (p1.y - p0.y) / chord
        val nx = -uy
        val ny = ux
        val midX = 0.25f * p0.x + 0.50f * pc.x + 0.25f * p1.x
        val midY = 0.25f * p0.y + 0.50f * pc.y + 0.25f * p1.y
        val bowHeight = abs((midX - p0.x) * nx + (midY - p0.y) * ny)
        if (bowHeight < max(12f, chord * 0.055f)) return null

        var sumSq = 0.0
        var peakIdx = 0
        var maxSide = 0f
        for (i in 0 until m) {
            val t = ts[i].toFloat().coerceIn(0f, 1f)
            val omt = 1f - t
            val bx = omt * omt * p0.x + 2f * omt * t * pc.x + t * t * p1.x
            val by = omt * omt * p0.y + 2f * omt * t * pc.y + t * t * p1.y
            val err = hypot(shaft[i].x - bx, shaft[i].y - by)
            sumSq += (err * err).toDouble()
            val side = abs((shaft[i].x - p0.x) * nx + (shaft[i].y - p0.y) * ny)
            if (side > maxSide) {
                maxSide = side
                peakIdx = i
            }
        }
        val rms = sqrt(sumSq / m.toDouble()).toFloat()
        val scale = max(bowHeight, chord * 0.25f)
        if (rms / scale > 0.075f) return null

        // Reject sharp L-corners / coordinate axes where 2 straight segments beat the smooth curve
        val peakPt = shaft[peakIdx]
        var sumVSq = 0.0
        for (i in 0 until m) {
            val dv = if (i <= peakIdx) {
                pointToSegmentDistance(shaft[i].x, shaft[i].y, p0.x, p0.y, peakPt.x, peakPt.y)
            } else {
                pointToSegmentDistance(shaft[i].x, shaft[i].y, peakPt.x, peakPt.y, baseEnd.x, baseEnd.y)
            }
            sumVSq += (dv * dv).toDouble()
        }
        val vRms = sqrt(sumVSq / m.toDouble()).toFloat()
        if (rms >= vRms * 0.85f) return null

        return EditableCurve(p0 = p0, pc = pc, p1 = p1, hasArrowHead = true)
    }

    fun buildCurvedTouchPoints(
        p0: Pt,
        pc: Pt,
        p1: Pt,
        hasArrowHead: Boolean,
        medianPressure: Float,
        baseSize: Float,
        baseTimestamp: Long,
    ): TouchPointList {
        val pts = if (hasArrowHead) sampleCurvedArrow(p0, pc, p1) else sampleQuadBezier(p0, pc, p1)
        val out = TouchPointList()
        pts.forEachIndexed { idx, p ->
            out.add(TouchPoint(p.x, p.y, medianPressure, baseSize, baseTimestamp + idx * 4L))
        }
        return out
    }

    /**
     * Moves either the start endpoint ([moveStart] = true) or end endpoint ([moveStart] = false)
     * of a quadratic Bezier curve ([p0], [pc], [p1]) to [targetPt], keeping BOTH the opposite
     * endpoint AND the middle apex handle (`B(0.5)`) strictly fixed at their exact positions.
     * Enforces a safe minimum chord length ([minChordPx]) from the pinned endpoint.
     */
    fun moveCurveEndpoint(
        p0: Pt,
        pc: Pt,
        p1: Pt,
        moveStart: Boolean,
        targetPt: Pt,
        minChordPx: Float = 24f,
    ): Triple<Pt, Pt, Pt> {
        val oldDx = p1.x - p0.x
        val oldDy = p1.y - p0.y
        val oldChord = hypot(oldDx, oldDy).coerceAtLeast(1e-3f)
        val oldUx = oldDx / oldChord
        val oldUy = oldDy / oldChord

        val fixedApex = Pt(
            0.25f * p0.x + 0.50f * pc.x + 0.25f * p1.x,
            0.25f * p0.y + 0.50f * pc.y + 0.25f * p1.y,
        )

        val pinned = if (moveStart) p1 else p0
        val moveDx = targetPt.x - pinned.x
        val moveDy = targetPt.y - pinned.y
        val moveLen = hypot(moveDx, moveDy)
        val clampedTarget = if (moveLen < minChordPx) {
            if (moveLen >= 1e-3f) {
                Pt(pinned.x + moveDx / moveLen * minChordPx, pinned.y + moveDy / moveLen * minChordPx)
            } else {
                val sign = if (moveStart) -1f else 1f
                Pt(pinned.x + sign * oldUx * minChordPx, pinned.y + sign * oldUy * minChordPx)
            }
        } else {
            targetPt
        }

        val newP0 = if (moveStart) clampedTarget else p0
        val newP1 = if (moveStart) p1 else clampedTarget
        val newPc = computeControlPointForApex(newP0, newP1, fixedApex)
        return Triple(newP0, newPc, newP1)
    }

    data class EditableStraightArrow(
        val tail: Pt,
        val tip: Pt,
    )

    data class EditableStraightSegment(
        val start: Pt,
        val end: Pt,
        val hasArrowHead: Boolean,
    )

    enum class AxesHandleKind {
        ORIGIN,
        Y_POS,
        Y_NEG,
        X_POS,
        X_NEG,
    }

    data class EditableCoordinateAxes(
        val origin: Pt,
        val yPosTip: Pt,
        val yNegEnd: Pt,
        val xPosTip: Pt,
        val xNegEnd: Pt,
    )

    /**
     * Detects a committed straight line (without arrowhead) so Lasso can display draggable
     * start & end endpoint handles with gentle 0° / 45° / 90° angle snapping.
     */
    fun detectEditableStraightLine(points: List<Pt>): EditableStraightSegment? {
        if (points.size < 8) return null
        val start = points.first()
        val end = points.last()
        val dx = end.x - start.x
        val dy = end.y - start.y
        val chord = hypot(dx, dy)
        if (chord < 36f) return null
        val ux = dx / chord
        val uy = dy / chord

        val straightTol = max(3.5f, chord * 0.02f)
        var pathLen = 0f
        var prevU = 0f
        var backTrack = 0f
        for (i in points.indices) {
            val p = points[i]
            val d = pointToSegmentDistance(p.x, p.y, start.x, start.y, end.x, end.y)
            if (d > straightTol) return null
            val u = (p.x - start.x) * ux + (p.y - start.y) * uy
            if (i > 0) {
                pathLen += hypot(p.x - points[i - 1].x, p.y - points[i - 1].y)
                if (u < prevU) backTrack += (prevU - u)
            }
            prevU = u
        }
        if (pathLen > chord * 1.06f || backTrack > chord * 0.04f) return null
        return EditableStraightSegment(start = start, end = end, hasArrowHead = false)
    }

    /**
     * Detects either a committed Straight Arrow or Straight Line for direct 2-endpoint editing.
     */
    fun detectEditableStraightSegment(points: List<Pt>): EditableStraightSegment? {
        if (points.size < 8) return null
        if (detectEditableCoordinateAxes(points) != null) return null
        detectEditableStraightArrow(points)?.let { a ->
            return EditableStraightSegment(start = a.tail, end = a.tip, hasArrowHead = true)
        }
        return detectEditableStraightLine(points)
    }

    /**
     * Snaps a dragged straight line/arrow endpoint relative to [pinned] to exact 0° / 45° / 90°
     * increments when within ±[angleSnapDeg] degrees, and enforces [minLengthPx].
     */
    fun snapStraightSegmentEndpoint(
        pinned: Pt,
        rawTarget: Pt,
        minLengthPx: Float = 24f,
        angleSnapDeg: Float = 5.0f,
    ): Pt {
        val dx = rawTarget.x - pinned.x
        val dy = rawTarget.y - pinned.y
        val rawLen = hypot(dx, dy)
        val len = rawLen.coerceAtLeast(minLengthPx)
        if (rawLen < 1e-3f) {
            return Pt(pinned.x + minLengthPx, pinned.y)
        }
        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        val nearestStep = round(deg / 45.0) * 45.0
        val finalRad = if (abs(deg - nearestStep) <= angleSnapDeg.toDouble()) {
            Math.toRadians(nearestStep)
        } else {
            Math.toRadians(deg)
        }
        return Pt(
            pinned.x + (cos(finalRad) * len).toFloat(),
            pinned.y + (sin(finalRad) * len).toFloat(),
        )
    }

    fun buildStraightSegmentTouchPoints(
        start: Pt,
        end: Pt,
        hasArrowHead: Boolean,
        medianPressure: Float,
        baseSize: Float,
        baseTimestamp: Long,
    ): TouchPointList {
        val pts = if (hasArrowHead) {
            sampleArrow(start.x, start.y, end.x, end.y)
        } else {
            sampleLine(start.x, start.y, end.x, end.y)
        }
        val out = TouchPointList()
        pts.forEachIndexed { idx, p ->
            out.add(TouchPoint(p.x, p.y, medianPressure, baseSize, baseTimestamp + idx * 4L))
        }
        return out
    }

    /**
     * Adjusts a single arm tip (`Y_POS`, `Y_NEG`, `X_POS`, `X_NEG`) along its axis line while
     * keeping the other 3 arms & origin strictly fixed, OR slides the cross `ORIGIN` inside the
     * axes extents while keeping both bars straight and outer bounds aligned.
     */
    fun adjustCoordinateAxesHandle(
        axes: EditableCoordinateAxes,
        handle: AxesHandleKind,
        targetPt: Pt,
        minArmPx: Float = 36f,
    ): EditableCoordinateAxes {
        val o = axes.origin
        val ydx = axes.yPosTip.x - o.x
        val ydy = axes.yPosTip.y - o.y
        val yPosLen = hypot(ydx, ydy).coerceAtLeast(1f)
        val uYx = ydx / yPosLen
        val uYy = ydy / yPosLen

        val xdx = axes.xPosTip.x - o.x
        val xdy = axes.xPosTip.y - o.y
        val xPosLen = hypot(xdx, xdy).coerceAtLeast(1f)
        val uXx = xdx / xPosLen
        val uXy = xdy / xPosLen

        val relX = targetPt.x - o.x
        val relY = targetPt.y - o.y

        return when (handle) {
            AxesHandleKind.Y_POS -> {
                val len = (relX * uYx + relY * uYy).coerceAtLeast(minArmPx)
                axes.copy(yPosTip = Pt(o.x + uYx * len, o.y + uYy * len))
            }

            AxesHandleKind.Y_NEG -> {
                val rawLen = -(relX * uYx + relY * uYy)
                val end = if (rawLen < 14f) o else Pt(o.x - uYx * rawLen, o.y - uYy * rawLen)
                axes.copy(yNegEnd = end)
            }

            AxesHandleKind.X_POS -> {
                val len = (relX * uXx + relY * uXy).coerceAtLeast(minArmPx)
                axes.copy(xPosTip = Pt(o.x + uXx * len, o.y + uXy * len))
            }

            AxesHandleKind.X_NEG -> {
                val rawLen = -(relX * uXx + relY * uXy)
                val end = if (rawLen < 14f) o else Pt(o.x - uXx * rawLen, o.y - uXy * rawLen)
                axes.copy(xNegEnd = end)
            }

            AxesHandleKind.ORIGIN -> {
                // Solve a * uX + b * uY = (relX, relY) so sliding origin works at any rotation/skew
                val det = uXx * uYy - uXy * uYx
                if (abs(det) < 0.15f) return axes
                val a = (relX * uYy - relY * uYx) / det
                val b = (uXx * relY - uXy * relX) / det

                val xNegLen = hypot(axes.xNegEnd.x - o.x, axes.xNegEnd.y - o.y)
                val yNegLen = hypot(axes.yNegEnd.x - o.x, axes.yNegEnd.y - o.y)
                val hasNegX = xNegLen > 4f
                val hasNegY = yNegLen > 4f

                val minA = if (hasNegX) -(xNegLen - 14f).coerceAtLeast(0f) else -2000f
                val maxA = (xPosLen - minArmPx).coerceAtLeast(0f)
                val clampedA = a.coerceIn(minA, maxA)

                val minB = if (hasNegY) -(yNegLen - 14f).coerceAtLeast(0f) else -2000f
                val maxB = (yPosLen - minArmPx).coerceAtLeast(0f)
                val clampedB = b.coerceIn(minB, maxB)

                val newOrigin = Pt(
                    o.x + uXx * clampedA + uYx * clampedB,
                    o.y + uXy * clampedA + uYy * clampedB,
                )
                val newYPos = Pt(axes.yPosTip.x + uXx * clampedA, axes.yPosTip.y + uXy * clampedA)
                val newYNeg = if (hasNegY) {
                    Pt(axes.yNegEnd.x + uXx * clampedA, axes.yNegEnd.y + uXy * clampedA)
                } else {
                    newOrigin
                }
                val newXPos = Pt(axes.xPosTip.x + uYx * clampedB, axes.xPosTip.y + uYy * clampedB)
                val newXNeg = if (hasNegX) {
                    Pt(axes.xNegEnd.x + uYx * clampedB, axes.xNegEnd.y + uYy * clampedB)
                } else {
                    newOrigin
                }
                EditableCoordinateAxes(
                    origin = newOrigin,
                    yPosTip = newYPos,
                    yNegEnd = newYNeg,
                    xPosTip = newXPos,
                    xNegEnd = newXNeg,
                )
            }
        }
    }

    fun buildCoordinateAxesTouchPoints(
        axes: EditableCoordinateAxes,
        medianPressure: Float,
        baseSize: Float,
        baseTimestamp: Long,
    ): TouchPointList {
        val pts = sampleCoordinateAxesFromEndpoints(
            origin = axes.origin,
            yPosTip = axes.yPosTip,
            yNegEnd = axes.yNegEnd,
            xPosTip = axes.xPosTip,
            xNegEnd = axes.xNegEnd,
        )
        val out = TouchPointList()
        pts.forEachIndexed { idx, p ->
            out.add(TouchPoint(p.x, p.y, medianPressure, baseSize, baseTimestamp + idx * 4L))
        }
        return out
    }

    /**
     * Detects a committed straight filled arrow (emitted by [sampleArrow]) so Lasso resize and
     * non-uniform edge-stretch can transform the shaft endpoints while keeping the arrowhead at
     * [FIXED_ARROW_HEAD_LEN_PX] without bloating, shrinking, or distorting.
     */
    fun detectEditableStraightArrow(points: List<Pt>): EditableStraightArrow? {
        if (points.size < 34) return null
        val tail = points.first()
        val tip = points.last()
        val chord = hypot(tip.x - tail.x, tip.y - tail.y)
        if (chord < 36f) return null

        var turnIdx = -1
        for (i in 3 until points.size - 10) {
            var back = i - 1
            while (back > 0 && hypot(points[i].x - points[back].x, points[i].y - points[back].y) < 3f) {
                back--
            }
            var fwd = i + 1
            while (fwd < points.lastIndex && hypot(points[fwd].x - points[i].x, points[fwd].y - points[i].y) < 3f) {
                fwd++
            }
            val inDx = points[i].x - points[back].x
            val inDy = points[i].y - points[back].y
            val outDx = points[fwd].x - points[i].x
            val outDy = points[fwd].y - points[i].y
            val inLen = hypot(inDx, inDy)
            val outLen = hypot(outDx, outDy)
            if (inLen < 2.5f || outLen < 2.5f) continue
            if ((inDx * outDx + inDy * outDy) / (inLen * outLen) < 0.35f) {
                turnIdx = i
                break
            }
        }
        if (turnIdx < 4 || points.size - turnIdx < 20) return null

        val baseEnd = points[turnIdx]
        val shaftLen = hypot(baseEnd.x - tail.x, baseEnd.y - tail.y)
        val tailGap = hypot(tip.x - baseEnd.x, tip.y - baseEnd.y)
        if (shaftLen < 20f || tailGap < 10f || tailGap > chord * 0.55f) return null

        val straightTol = max(3.5f, chord * 0.025f)
        for (i in 1..turnIdx) {
            val d = pointToSegmentDistance(points[i].x, points[i].y, tail.x, tail.y, tip.x, tip.y)
            if (d > straightTol) return null
        }

        var maxHeadDist = 0f
        var sharpTurns = 0
        for (i in turnIdx + 1 until points.size) {
            val d = hypot(points[i].x - tip.x, points[i].y - tip.y)
            if (d > maxHeadDist) maxHeadDist = d
            if (i in (turnIdx + 2) until points.lastIndex) {
                val ax = points[i].x - points[i - 1].x
                val ay = points[i].y - points[i - 1].y
                val bx = points[i + 1].x - points[i].x
                val by = points[i + 1].y - points[i].y
                val la = hypot(ax, ay)
                val lb = hypot(bx, by)
                if (la >= 1.5f && lb >= 1.5f && (ax * bx + ay * by) / (la * lb) < -0.25f) {
                    sharpTurns++
                }
            }
        }
        if (maxHeadDist > max(tailGap * 1.45f, 24f)) return null
        if (sharpTurns < 3) return null

        return EditableStraightArrow(tail = tail, tip = tip)
    }

    sealed class EditableArrowOrAxes {
        data class StraightArrow(val tail: Pt, val tip: Pt) : EditableArrowOrAxes()
        data class CurvedArrow(val p0: Pt, val pc: Pt, val p1: Pt) : EditableArrowOrAxes()
        data class CoordinateAxes(
            val origin: Pt,
            val yPosTip: Pt,
            val yNegEnd: Pt,
            val xPosTip: Pt,
            val xNegEnd: Pt,
        ) : EditableArrowOrAxes()
    }

    /**
     * Detects a committed Straight Arrow, Curved Arrow, or (+) / (L) Coordinate Axes so both
     * live Lasso preview and committed transforms keep arrowheads at a crisp constant size.
     */
    fun detectEditableArrowOrAxes(points: List<Pt>): EditableArrowOrAxes? {
        if (points.size < 34) return null
        detectEditableCoordinateAxes(points)?.let { axes ->
            return EditableArrowOrAxes.CoordinateAxes(
                origin = axes.origin,
                yPosTip = axes.yPosTip,
                yNegEnd = axes.yNegEnd,
                xPosTip = axes.xPosTip,
                xNegEnd = axes.xNegEnd,
            )
        }
        detectEditableStraightArrow(points)?.let { arrow ->
            return EditableArrowOrAxes.StraightArrow(tail = arrow.tail, tip = arrow.tip)
        }
        detectCommittedCurvedArrow(points)?.let { curve ->
            return EditableArrowOrAxes.CurvedArrow(p0 = curve.p0, pc = curve.pc, p1 = curve.p1)
        }
        return null
    }

    /**
     * Detects committed (+) or (L) coordinate axes with dual solid filled arrowheads so Lasso
     * resize and edge-stretch can transform the axis lengths while keeping both arrowheads at
     * [FIXED_ARROW_HEAD_LEN_PX] with zero distortion.
     */
    fun detectEditableCoordinateAxes(points: List<Pt>): EditableCoordinateAxes? {
        if (points.size < 72) return null
        val yPosTip = points.first()
        val xPosTip = points.last()
        val tipSpan = hypot(xPosTip.x - yPosTip.x, xPosTip.y - yPosTip.y)
        if (tipSpan < 48f) return null

        // Count sharp scanline reversals in a prefix/suffix arrowhead cluster
        fun countSharpTurns(startIdx: Int, endIdx: Int): Int {
            var turns = 0
            for (i in (startIdx + 1) until endIdx) {
                val ax = points[i].x - points[i - 1].x
                val ay = points[i].y - points[i - 1].y
                val bx = points[i + 1].x - points[i].x
                val by = points[i + 1].y - points[i].y
                val la = hypot(ax, ay)
                val lb = hypot(bx, by)
                if (la >= 1.5f && lb >= 1.5f && (ax * bx + ay * by) / (la * lb) < -0.25f) {
                    turns++
                }
            }
            return turns
        }

        // Checks whether stepping by [step] (+1 or -1) from [startIdx] produces a clean straight
        // shaft aligned with the radial direction (radX, radY) from its arrowhead tip.
        fun hasAlignedStraightRun(startIdx: Int, step: Int, radX: Float, radY: Float): Boolean {
            val minCount = 5
            val endIdx = startIdx + step * minCount
            if (endIdx !in points.indices) return false
            val base = points[startIdx]
            val far = points[endIdx]
            val runDx = far.x - base.x
            val runDy = far.y - base.y
            val runLen = hypot(runDx, runDy)
            if (runLen < 8f) return false
            val rux = runDx / runLen
            val ruy = runDy / runLen
            if (rux * radX + ruy * radY < 0.96f) return false
            for (k in 0 until minCount) {
                val a = points[startIdx + step * k]
                val b = points[startIdx + step * (k + 1)]
                val sx = b.x - a.x
                val sy = b.y - a.y
                val sl = hypot(sx, sy)
                if (sl < 0.5f) return false
                if ((sx * rux + sy * ruy) / sl < 0.96f) return false
            }
            return true
        }

        // 1. Scan forward from the +Y arrowhead to find the exact exit into the straight Y shaft
        var yBaseIdx = -1
        for (i in 20..(points.size - 40)) {
            val prev = points[i - 1]
            val cur = points[i]
            val next = points[i + 1]
            val ax = cur.x - prev.x
            val ay = cur.y - prev.y
            val bx = next.x - cur.x
            val by = next.y - cur.y
            val la = hypot(ax, ay)
            val lb = hypot(bx, by)
            if (la < 0.8f || lb < 0.8f || (ax * bx + ay * by) / (la * lb) >= 0.75f) continue
            val gx = cur.x - yPosTip.x
            val gy = cur.y - yPosTip.y
            val gap = hypot(gx, gy)
            if (gap < 10f || gap > max(90f, tipSpan * 0.48f)) continue
            if (hasAlignedStraightRun(i, +1, gx / gap, gy / gap) && countSharpTurns(0, i) >= 3) {
                yBaseIdx = i
                break
            }
        }
        if (yBaseIdx < 20) return null

        // 2. Scan backward from the +X arrowhead to find the exact entry from the straight X shaft
        var xBaseIdx = -1
        for (i in (points.lastIndex - 20) downTo (yBaseIdx + 8)) {
            val prev = points[i - 1]
            val cur = points[i]
            val next = points[i + 1]
            val ax = cur.x - prev.x
            val ay = cur.y - prev.y
            val bx = next.x - cur.x
            val by = next.y - cur.y
            val la = hypot(ax, ay)
            val lb = hypot(bx, by)
            if (la < 0.8f || lb < 0.8f || (ax * bx + ay * by) / (la * lb) >= 0.75f) continue
            val gx = cur.x - xPosTip.x
            val gy = cur.y - xPosTip.y
            val gap = hypot(gx, gy)
            if (gap < 10f || gap > max(90f, tipSpan * 0.48f)) continue
            if (hasAlignedStraightRun(i, -1, gx / gap, gy / gap) && countSharpTurns(i, points.lastIndex) >= 3) {
                xBaseIdx = i
                break
            }
        }
        if (xBaseIdx <= yBaseIdx + 8) return null

        // Verify start/end arrowhead clusters stay compact around their tips
        val yHeadGap = hypot(points[yBaseIdx].x - yPosTip.x, points[yBaseIdx].y - yPosTip.y)
        val xHeadGap = hypot(xPosTip.x - points[xBaseIdx].x, xPosTip.y - points[xBaseIdx].y)
        for (i in 0..yBaseIdx) {
            if (hypot(points[i].x - yPosTip.x, points[i].y - yPosTip.y) > max(yHeadGap * 1.5f, 26f)) return null
        }
        for (i in xBaseIdx..points.lastIndex) {
            if (hypot(points[i].x - xPosTip.x, points[i].y - xPosTip.y) > max(xHeadGap * 1.5f, 26f)) return null
        }

        // 3. Extract the two straight axis directions from the shaft immediately after yBaseIdx and before xBaseIdx
        val yProbeIdx = min(yBaseIdx + 5, xBaseIdx - 1)
        val xProbeIdx = max(xBaseIdx - 5, yBaseIdx + 1)
        val yDirX = points[yProbeIdx].x - points[yBaseIdx].x
        val yDirY = points[yProbeIdx].y - points[yBaseIdx].y
        val yDirLen = hypot(yDirX, yDirY)
        val xDirX = points[xBaseIdx].x - points[xProbeIdx].x
        val xDirY = points[xBaseIdx].y - points[xProbeIdx].y
        val xDirLen = hypot(xDirX, xDirY)
        if (yDirLen < 4f || xDirLen < 4f) return null
        val uyx = yDirX / yDirLen
        val uyy = yDirY / yDirLen
        val uxx = xDirX / xDirLen
        val uxy = xDirY / xDirLen

        // Axes must cross at a clear angle (35..145 deg, allowing rotated + non-uniformly stretched axes)
        val axisCos = (uyx * uxx + uyy * uxy).toDouble().coerceIn(-1.0, 1.0)
        val axisDeg = Math.toDegrees(kotlin.math.acos(axisCos))
        if (axisDeg < 35.0 || axisDeg > 145.0) return null

        // Solve exact line intersection of Y-line (through yPosTip along uY) and X-line (through xPosTip along uX)
        // yPosTip + s*uY = xPosTip + t*uX
        val det = uyx * (-uxy) - uyy * (-uxx)
        if (abs(det) < 0.25f) return null
        val rhsX = xPosTip.x - yPosTip.x
        val rhsY = xPosTip.y - yPosTip.y
        val sOrigin = (rhsX * (-uxy) - rhsY * (-uxx)) / det
        val origin = Pt(yPosTip.x + sOrigin * uyx, yPosTip.y + sOrigin * uyy)

        val yPosLen = hypot(yPosTip.x - origin.x, yPosTip.y - origin.y)
        val xPosLen = hypot(xPosTip.x - origin.x, xPosTip.y - origin.y)
        if (yPosLen < 24f || xPosLen < 24f) return null

        // Find farthest extension along +uY (negative Y arm) and -uX (negative X arm) among shaft points
        var maxYProj = 0f
        var yNegEnd = origin
        var maxNegXProj = 0f
        var xNegEnd = origin
        val axisTol = max(5f, tipSpan * 0.02f)

        for (i in yBaseIdx..xBaseIdx) {
            val p = points[i]
            val vx = p.x - origin.x
            val vy = p.y - origin.y
            val distToYLine = abs(vx * (-uyy) + vy * uyx)
            val distToXLine = abs(vx * (-uxy) + vy * uxx)
            if (min(distToYLine, distToXLine) > axisTol) return null
            if (distToYLine <= axisTol && distToYLine <= distToXLine) {
                val projY = vx * uyx + vy * uyy
                if (projY > maxYProj) {
                    maxYProj = projY
                    yNegEnd = p
                }
            }
            if (distToXLine <= axisTol && distToXLine <= distToYLine) {
                val projNegX = -(vx * uxx + vy * uxy)
                if (projNegX > maxNegXProj) {
                    maxNegXProj = projNegX
                    xNegEnd = p
                }
            }
        }
        if (maxYProj < 8f) yNegEnd = origin
        if (maxNegXProj < 8f) xNegEnd = origin

        return EditableCoordinateAxes(
            origin = origin,
            yPosTip = yPosTip,
            yNegEnd = yNegEnd,
            xPosTip = xPosTip,
            xNegEnd = xNegEnd,
        )
    }

    /**
     * Transforms a Straight Arrow, Curved Arrow, or (+) / (L) Coordinate Axes via [transformPt]
     * by transforming only its geometric skeleton and regenerating fixed-size filled arrowheads
     * ([FIXED_ARROW_HEAD_LEN_PX]). Returns null for non-arrow strokes so callers fall back to raw points.
     */
    fun transformArrowOrAxesPreservingHeadSize(
        src: TouchPointList,
        transformPt: (Float, Float) -> Pair<Float, Float>,
    ): TouchPointList? {
        val raw = src.points ?: return null
        if (raw.size < 34) return null
        val pts = raw.mapNotNull { p -> if (p != null) Pt(p.x, p.y) else null }
        val detected = detectEditableArrowOrAxes(pts) ?: return null
        val pressures = raw.mapNotNull { it?.pressure }.filter { it > 0f }.sorted()
        val medianPressure = if (pressures.isNotEmpty()) pressures[pressures.size / 2] else 0.5f
        val baseSize = raw.firstOrNull()?.size?.takeIf { it > 0f } ?: 1.0f
        val baseTs = raw.firstOrNull()?.timestamp ?: System.currentTimeMillis()

        fun mapPt(p: Pt): Pt {
            val (nx, ny) = transformPt(p.x, p.y)
            return Pt(nx, ny)
        }

        fun pack(outPts: List<Pt>): TouchPointList {
            val out = TouchPointList()
            outPts.forEachIndexed { idx, p ->
                out.add(TouchPoint(p.x, p.y, medianPressure, baseSize, baseTs + idx * 4L))
            }
            return out
        }

        return when (detected) {
            is EditableArrowOrAxes.CoordinateAxes -> pack(
                sampleCoordinateAxesFromEndpoints(
                    origin = mapPt(detected.origin),
                    yPosTip = mapPt(detected.yPosTip),
                    yNegEnd = mapPt(detected.yNegEnd),
                    xPosTip = mapPt(detected.xPosTip),
                    xNegEnd = mapPt(detected.xNegEnd),
                ),
            )
            is EditableArrowOrAxes.StraightArrow -> {
                val newTail = mapPt(detected.tail)
                val newTip = mapPt(detected.tip)
                if (hypot(newTip.x - newTail.x, newTip.y - newTail.y) >= 16f) {
                    pack(sampleArrow(newTail.x, newTail.y, newTip.x, newTip.y))
                } else {
                    null
                }
            }
            is EditableArrowOrAxes.CurvedArrow -> {
                val newP0 = mapPt(detected.p0)
                val newPc = mapPt(detected.pc)
                val newP1 = mapPt(detected.p1)
                if (hypot(newP1.x - newP0.x, newP1.y - newP0.y) >= 16f) {
                    pack(sampleCurvedArrow(newP0, newPc, newP1))
                } else {
                    null
                }
            }
        }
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
        recognizeClosedLoop(trimmed, minX, minY, maxX, maxY, w, h, pathLen, start, end)?.let { return it }

        // 4. Periodic Sinusoidal Wave detection (Sine / Cosine / -Sine / -Cosine)
        recognizeWave(trimmed, minX, minY, maxX, maxY, w, h)?.let { return it }

        // 5. First-Quadrant Coordinate Axes (L-axes at 90° with filled arrowheads)
        recognizeCoordinateAxes(trimmed)?.let { return it }

        // 6. Curved Arrow (smooth quadratic arc shaft + filled arrowhead)
        recognizeCurvedArrow(trimmed)?.let { return it }

        // 7. Smooth Arc / Parabola / Open Curved Line
        recognizeArcOrParabola(trimmed, w, h, pathLen)?.let { return it }

        return null
    }

    private fun recognizeClosedLoop(
        trimmed: List<Pt>,
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
        w: Float,
        h: Float,
        pathLen: Float,
        start: Pt,
        end: Pt,
    ): RecognitionResult? {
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

    /**
     * Recognizes periodic sinusoidal waves (sin, -sin, cos, -cos, and arbitrary phase shifts)
     * drawn horizontally left-to-right or right-to-left using uniform arc-length resampling,
     * smoothed extrema validation, and closed-form 3x3 linear least-squares harmonic fitting.
     */
    private fun recognizeWave(
        trimmed: List<Pt>,
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
        w: Float,
        h: Float,
    ): RecognitionResult? {
        if (trimmed.size < 14) return null
        val start = trimmed.first()
        val end = trimmed.last()
        val rawDx = end.x - start.x
        val spanX = abs(rawDx)
        if (spanX < 95f || h < 34f) return null
        if (spanX < w * 0.88f) return null

        val dir = if (rawDx >= 0f) 1f else -1f
        var forwardX = 0f
        var backwardX = 0f
        var currentBackRun = 0f
        var maxBackRun = 0f
        for (i in 1 until trimmed.size) {
            val stepX = (trimmed[i].x - trimmed[i - 1].x) * dir
            if (stepX >= 0f) {
                forwardX += stepX
                currentBackRun = 0f
            } else {
                val back = -stepX
                backwardX += back
                currentBackRun += back
                if (currentBackRun > maxBackRun) maxBackRun = currentBackRun
            }
        }
        if (forwardX <= 0f) return null
        if (backwardX > forwardX * 0.12f) return null
        if (maxBackRun > max(24f, spanX * 0.08f)) return null

        val sampled = resampleUniformArcLength(trimmed, WAVE_RESAMPLE_COUNT)
        val n = sampled.size
        val us = FloatArray(n) { i -> ((sampled[i].x - start.x) * dir).coerceIn(0f, spanX) }
        val ys = FloatArray(n) { i -> sampled[i].y }
        val smoothY = smoothWaveY(ys)

        val prominence = max(14f, h * 0.28f)
        val interiorExtrema = countInteriorAlternatingExtrema(us, smoothY, spanX, prominence)
        if (interiorExtrema < 1 || interiorExtrema > 10) return null

        var meanY = 0.0
        for (y in ys) meanY += y.toDouble()
        meanY /= n.toDouble()
        var sst = 0.0
        for (y in ys) {
            val d = y.toDouble() - meanY
            sst += d * d
        }
        if (sst <= 1e-3) return null

        var bestCycles = 0.0
        var bestC = 0.0
        var bestA = 0.0
        var bestB = 0.0
        var bestSse = Double.MAX_VALUE

        fun evalCycles(cycles: Double) {
            val omega = (2.0 * PI * cycles) / spanX.toDouble()
            val fit = fitSinusoidLinearLeastSquares(us, ys, omega) ?: return
            if (fit.sse < bestSse) {
                bestSse = fit.sse
                bestCycles = cycles
                bestC = fit.c
                bestA = fit.a
                bestB = fit.b
            }
        }

        // Coarse search across 0.80..4.60 cycles (step 0.05) followed by fine 0.005 refinement
        var cStep = 0.80
        while (cStep <= 4.6001) {
            evalCycles(cStep)
            cStep += 0.05
        }
        if (bestSse == Double.MAX_VALUE) return null

        val fineStart = (bestCycles - 0.06).coerceAtLeast(0.78)
        val fineEnd = (bestCycles + 0.06).coerceAtMost(4.65)
        var fStep = fineStart
        while (fStep <= fineEnd + 1e-6) {
            evalCycles(fStep)
            fStep += 0.005
        }

        val cycles = bestCycles.toFloat()
        val baselineY = bestC.toFloat()
        val amplitude = hypot(bestA, bestB).toFloat()
        if (!amplitude.isFinite() || amplitude < 18f) return null
        if (cycles < 0.82f || cycles > 4.55f) return null

        val wavelength = spanX / cycles
        if (wavelength < 95f || wavelength < amplitude * 1.35f) return null

        val rms = sqrt(bestSse / n.toDouble()).toFloat()
        val normRms = rms / amplitude
        val rSquared = 1.0 - (bestSse / sst)
        if (normRms > 0.24f || rSquared < 0.84) return null

        // Both upper and lower half-cycles must be substantially present around the fitted baseline
        val above = baselineY - minY
        val below = maxY - baselineY
        if (above < amplitude * 0.58f || below < amplitude * 0.58f) return null
        if (above > amplitude * 1.55f || below > amplitude * 1.55f) return null

        // Android +Y is downward: y = c + a*cos(w*u) + b*sin(w*u) = y0 - A*sin(w*u + phi)
        var phase = atan2(-bestA, -bestB)
        while (phase <= -PI) phase += 2.0 * PI
        while (phase > PI) phase -= 2.0 * PI

        // Single-interior-extremum guard: allow a true 1-cycle cos(x) / -cos(x) with flat cosine
        // shoulders at both ends, while rejecting V chevrons, parabolas, and single half-sine arches.
        if (interiorExtrema == 1) {
            if (normRms > 0.16f || rSquared < 0.90) return null
            if (cycles < 0.86f || cycles > 1.20f) return null
            val symmetry = min(above, below) / max(above, below).coerceAtLeast(1f)
            if (symmetry < 0.72f) return null
            if (abs(cos(phase)) > 0.38) return null

            val y00 = sampleYAtFraction(us, smoothY, spanX, 0.00f)
            val y12 = sampleYAtFraction(us, smoothY, spanX, 0.12f)
            val y15 = sampleYAtFraction(us, smoothY, spanX, 0.15f)
            val y35 = sampleYAtFraction(us, smoothY, spanX, 0.35f)
            val y65 = sampleYAtFraction(us, smoothY, spanX, 0.65f)
            val y85 = sampleYAtFraction(us, smoothY, spanX, 0.85f)
            val y88 = sampleYAtFraction(us, smoothY, spanX, 0.88f)
            val y100 = sampleYAtFraction(us, smoothY, spanX, 1.00f)

            val startEdgeSlope = abs(y12 - y00) / 0.12f
            val startMidSlope = abs(y35 - y15) / 0.20f
            val endEdgeSlope = abs(y100 - y88) / 0.12f
            val endMidSlope = abs(y85 - y65) / 0.20f
            if (startMidSlope <= 1e-3f || endMidSlope <= 1e-3f) return null
            if (startEdgeSlope > startMidSlope * 0.78f || endEdgeSlope > endMidSlope * 0.78f) return null
        }

        // Gently snap phase to canonical sin / cos / -sin / -cos when within +/- 32 deg of a quarter-turn
        val quarterTurn = PI * 0.5
        val nearestQuarterTurn = round(phase / quarterTurn) * quarterTurn
        val snappedPhase = if (abs(phase - nearestQuarterTurn) <= Math.toRadians(32.0)) {
            var p = nearestQuarterTurn
            while (p <= -PI) p += 2.0 * PI
            while (p > PI) p -= 2.0 * PI
            p.toFloat()
        } else {
            phase.toFloat()
        }

        // Gently snap cycle count to clean quarter-cycles (e.g. 1.0, 1.25, 1.5, 2.0, 2.5, 3.0)
        val nearestQuarterCycle = (round(cycles * 4f) / 4f).coerceAtLeast(0.75f)
        val snappedCycles = if (abs(cycles - nearestQuarterCycle) <= 0.11f) nearestQuarterCycle else cycles
        val periodPx = spanX / snappedCycles

        val wavePoints = sampleWave(
            startX = start.x,
            endX = end.x,
            baselineY = baselineY,
            amplitude = amplitude,
            periodPx = periodPx,
            phaseRad = snappedPhase,
        )
        return RecognitionResult(
            kind = RecognizedKind.SINE_WAVE,
            points = wavePoints,
            waveStartX = start.x,
            waveEndX = end.x,
            waveBaselineY = baselineY,
            waveAmplitude = amplitude,
            wavePeriodPx = periodPx,
            wavePhaseRad = snappedPhase,
            waveCycles = snappedCycles,
        )
    }

    private data class SinusoidFit(
        val c: Double,
        val a: Double,
        val b: Double,
        val sse: Double,
    )

    private fun fitSinusoidLinearLeastSquares(
        us: FloatArray,
        ys: FloatArray,
        omega: Double,
    ): SinusoidFit? {
        val n = us.size
        var sc = 0.0
        var ss = 0.0
        var scc = 0.0
        var sss = 0.0
        var scs = 0.0
        var r0 = 0.0
        var rc = 0.0
        var rs = 0.0
        val cosArr = DoubleArray(n)
        val sinArr = DoubleArray(n)

        for (i in 0 until n) {
            val theta = omega * us[i].toDouble()
            val cVal = cos(theta)
            val sVal = sin(theta)
            val yVal = ys[i].toDouble()
            cosArr[i] = cVal
            sinArr[i] = sVal
            sc += cVal
            ss += sVal
            scc += cVal * cVal
            sss += sVal * sVal
            scs += cVal * sVal
            r0 += yVal
            rc += yVal * cVal
            rs += yVal * sVal
        }

        // Solve symmetric 3x3 system:
        // [ n   sc   ss  ] [ c ]   [ r0 ]
        // [ sc  scc  scs ] [ a ] = [ rc ]
        // [ ss  scs  sss ] [ b ]   [ rs ]
        val m00 = n.toDouble()
        val c00 = scc * sss - scs * scs
        val c01 = -(sc * sss - scs * ss)
        val c02 = sc * scs - scc * ss
        val det = m00 * c00 + sc * c01 + ss * c02
        if (abs(det) < 1e-6) return null

        val c11 = m00 * sss - ss * ss
        val c12 = -(m00 * scs - sc * ss)
        val c22 = m00 * scc - sc * sc

        val c = (c00 * r0 + c01 * rc + c02 * rs) / det
        val a = (c01 * r0 + c11 * rc + c12 * rs) / det
        val b = (c02 * r0 + c12 * rc + c22 * rs) / det

        var sse = 0.0
        for (i in 0 until n) {
            val pred = c + a * cosArr[i] + b * sinArr[i]
            val err = ys[i].toDouble() - pred
            sse += err * err
        }
        return SinusoidFit(c = c, a = a, b = b, sse = sse)
    }

    private fun resampleUniformArcLength(points: List<Pt>, count: Int): Array<Pt> {
        val m = points.size
        val cumLen = FloatArray(m)
        for (i in 1 until m) {
            cumLen[i] = cumLen[i - 1] + hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        }
        val totalLen = cumLen[m - 1]
        if (totalLen <= 1e-4f) {
            return Array(count) { points.first() }
        }
        val out = Array(count) { points.first() }
        out[count - 1] = points.last()
        var segIdx = 0
        for (k in 1 until count - 1) {
            val target = totalLen * (k.toFloat() / (count - 1).toFloat())
            while (segIdx < m - 2 && cumLen[segIdx + 1] < target) {
                segIdx++
            }
            val segLen = (cumLen[segIdx + 1] - cumLen[segIdx]).coerceAtLeast(1e-5f)
            val frac = ((target - cumLen[segIdx]) / segLen).coerceIn(0f, 1f)
            val p0 = points[segIdx]
            val p1 = points[segIdx + 1]
            out[k] = Pt(p0.x + (p1.x - p0.x) * frac, p0.y + (p1.y - p0.y) * frac)
        }
        return out
    }

    private fun smoothWaveY(ys: FloatArray): FloatArray {
        val n = ys.size
        if (n < 5) return ys.copyOf()
        val pass1 = FloatArray(n)
        pass1[0] = ys[0]
        pass1[n - 1] = ys[n - 1]
        for (i in 1 until n - 1) {
            pass1[i] = 0.25f * ys[i - 1] + 0.50f * ys[i] + 0.25f * ys[i + 1]
        }
        val pass2 = FloatArray(n)
        pass2[0] = pass1[0]
        pass2[n - 1] = pass1[n - 1]
        for (i in 1 until n - 1) {
            pass2[i] = 0.25f * pass1[i - 1] + 0.50f * pass1[i] + 0.25f * pass1[i + 1]
        }
        return pass2
    }

    private fun countInteriorAlternatingExtrema(
        us: FloatArray,
        ys: FloatArray,
        spanX: Float,
        prominence: Float,
        edgeMarginFraction: Float = 0.06f,
    ): Int {
        val n = ys.size
        if (n < 6) return 0
        val marginLow = spanX * edgeMarginFraction
        val marginHigh = spanX * (1f - edgeMarginFraction)
        var dir = 0 // 0 = undetermined, +1 = climbing (looking for max), -1 = descending (looking for min)
        var minVal = ys[0]
        var maxVal = ys[0]
        var extremumVal = ys[0]
        var extremumU = us[0]
        var count = 0

        for (i in 1 until n) {
            val y = ys[i]
            val u = us[i]
            when (dir) {
                0 -> {
                    if (y < minVal) minVal = y
                    if (y > maxVal) maxVal = y
                    if (y >= minVal + prominence) {
                        dir = 1
                        extremumVal = y
                        extremumU = u
                    } else if (y <= maxVal - prominence) {
                        dir = -1
                        extremumVal = y
                        extremumU = u
                    }
                }
                1 -> {
                    if (y > extremumVal) {
                        extremumVal = y
                        extremumU = u
                    } else if (y <= extremumVal - prominence) {
                        if (extremumU in marginLow..marginHigh) count++
                        dir = -1
                        extremumVal = y
                        extremumU = u
                    }
                }
                -1 -> {
                    if (y < extremumVal) {
                        extremumVal = y
                        extremumU = u
                    } else if (y >= extremumVal + prominence) {
                        if (extremumU in marginLow..marginHigh) count++
                        dir = 1
                        extremumVal = y
                        extremumU = u
                    }
                }
            }
        }
        return count
    }

    private fun sampleYAtFraction(
        us: FloatArray,
        ys: FloatArray,
        spanX: Float,
        fraction: Float,
    ): Float {
        val targetU = (spanX * fraction).coerceIn(0f, spanX)
        if (targetU <= us.first()) return ys.first()
        if (targetU >= us.last()) return ys.last()
        for (i in 1 until us.size) {
            if (us[i] >= targetU) {
                val denom = (us[i] - us[i - 1]).coerceAtLeast(1e-4f)
                val t = ((targetU - us[i - 1]) / denom).coerceIn(0f, 1f)
                return ys[i - 1] + (ys[i] - ys[i - 1]) * t
            }
        }
        return ys.last()
    }

    private fun sampleWave(
        startX: Float,
        endX: Float,
        baselineY: Float,
        amplitude: Float,
        periodPx: Float,
        phaseRad: Float,
    ): List<Pt> {
        val span = abs(endX - startX).coerceAtLeast(1f)
        val cycles = span / periodPx.coerceAtLeast(1f)
        val steps = max((cycles * 40f).toInt(), (span / 5f).toInt()).coerceIn(32, 360)
        return (0..steps).map { i ->
            val t = i.toFloat() / steps.toFloat()
            val x = startX + (endX - startX) * t
            val u = span * t
            val y = evaluateWaveY(baselineY, amplitude, periodPx, phaseRad, u)
            Pt(x, y)
        }
    }

    private const val WAVE_RESAMPLE_COUNT = 96

    /**
     * Recognizes a single-stroke first-quadrant coordinate system (L-shape: vertical Y-axis UP +
     * horizontal X-axis RIGHT meeting at a crisp ~90 deg bottom-left origin) drawn either
     * top-down-then-right or right-to-left-then-up.
     */
    private fun recognizeCoordinateAxes(trimmed: List<Pt>): RecognitionResult? {
        if (trimmed.size < 10) return null
        val start = trimmed.first()
        val end = trimmed.last()
        val chord = hypot(end.x - start.x, end.y - start.y)
        if (chord < 90f) return null

        // Locate the sharpest interior corner maximizing perpendicular distance from start..end
        var cornerIdx = -1
        var maxCornerDist = 0f
        for (i in 3..trimmed.lastIndex - 3) {
            val d = pointToSegmentDistance(trimmed[i].x, trimmed[i].y, start.x, start.y, end.x, end.y)
            if (d > maxCornerDist) {
                maxCornerDist = d
                cornerIdx = i
            }
        }
        if (cornerIdx < 3 || maxCornerDist < 48f) return null
        val corner = trimmed[cornerIdx]

        // Measure straightness of leg 1 (start..corner) and leg 2 (corner..end)
        val leg1Len = hypot(corner.x - start.x, corner.y - start.y)
        val leg2Len = hypot(end.x - corner.x, end.y - corner.y)
        if (leg1Len < 75f || leg2Len < 75f) return null
        if (min(leg1Len, leg2Len) / max(leg1Len, leg2Len) < 0.22f) return null

        var leg1Path = 0f
        var leg1MaxDev = 0f
        for (i in 1..cornerIdx) {
            leg1Path += hypot(trimmed[i].x - trimmed[i - 1].x, trimmed[i].y - trimmed[i - 1].y)
            val d = pointToSegmentDistance(trimmed[i].x, trimmed[i].y, start.x, start.y, corner.x, corner.y)
            if (d > leg1MaxDev) leg1MaxDev = d
        }
        if (leg1Path > leg1Len * 1.15f || leg1MaxDev > max(16f, leg1Len * 0.085f)) return null

        var leg2Path = 0f
        var leg2MaxDev = 0f
        for (i in cornerIdx + 1..trimmed.lastIndex) {
            leg2Path += hypot(trimmed[i].x - trimmed[i - 1].x, trimmed[i].y - trimmed[i - 1].y)
            val d = pointToSegmentDistance(trimmed[i].x, trimmed[i].y, corner.x, corner.y, end.x, end.y)
            if (d > leg2MaxDev) leg2MaxDev = d
        }
        if (leg2Path > leg2Len * 1.15f || leg2MaxDev > max(16f, leg2Len * 0.085f)) return null

        // Vectors pointing OUTWARD from the origin corner along both legs
        val v1x = start.x - corner.x
        val v1y = start.y - corner.y
        val v2x = end.x - corner.x
        val v2y = end.y - corner.y

        // Corner interior angle must be ~90 deg (+/- 15 deg)
        val cosCorner = ((v1x * v2x + v1y * v2y) / (leg1Len * leg2Len)).toDouble().coerceIn(-1.0, 1.0)
        val cornerDeg = Math.toDegrees(kotlin.math.acos(cosCorner))
        if (cornerDeg < 75.0 || cornerDeg > 105.0) return null

        fun isUpVertical(vx: Float, vy: Float): Boolean {
            if (vy >= -60f) return false
            val degFromUp = Math.toDegrees(atan2(abs(vx).toDouble(), (-vy).toDouble()))
            return degFromUp <= 14.0
        }

        fun isRightHorizontal(vx: Float, vy: Float): Boolean {
            if (vx <= 60f) return false
            val degFromRight = Math.toDegrees(atan2(abs(vy).toDouble(), vx.toDouble()))
            return degFromRight <= 14.0
        }

        val yTipRaw: Pt
        val xTipRaw: Pt
        val endedOnY: Boolean
        when {
            isUpVertical(v1x, v1y) && isRightHorizontal(v2x, v2y) -> {
                // Classic L drawn top-down along Y, then right along X
                yTipRaw = start
                xTipRaw = end
                endedOnY = false
            }
            isRightHorizontal(v1x, v1y) && isUpVertical(v2x, v2y) -> {
                // Reverse L drawn right-to-left along X, then up along Y
                xTipRaw = start
                yTipRaw = end
                endedOnY = true
            }
            else -> return null
        }

        val ox = (corner.x + yTipRaw.x) * 0.5f
        val oy = (corner.y + xTipRaw.y) * 0.5f
        val xLen = (xTipRaw.x - ox).coerceAtLeast(75f)
        val yLen = (oy - yTipRaw.y).coerceAtLeast(75f)
        val (negXLen, negYLen) = resolveCoordinateAxesNegativeArms(ox, oy, xLen, yLen, gridSnap = null)
        return RecognitionResult(
            kind = RecognizedKind.COORDINATE_AXES,
            points = sampleCoordinateAxes(ox, oy, xLen, yLen, negXLen, negYLen),
            axesOrigin = Pt(ox, oy),
            axesXLen = xLen,
            axesYLen = yLen,
            axesEndedOnY = endedOnY,
        )
    }

    private data class QuadBezierFit(
        val p0: Pt,
        val pc: Pt,
        val p1: Pt,
        val chord: Float,
        val bowHeight: Float,
        val bezierRms: Float,
        val maxDist: Float,
        val vCornerRms: Float,
    )

    private fun fitSmoothQuadBezier(
        points: List<Pt>,
        minBowPx: Float,
        minBowChordRatio: Float,
        maxNormRms: Float,
        maxCornerRatio: Float,
        minChordMaxDimRatio: Float = 0.42f,
        maxPathChordRatio: Float = 2.25f,
        maxBackURatio: Float = 0.10f,
    ): QuadBezierFit? {
        if (points.size < 8) return null
        val p0 = points.first()
        val p1 = points.last()
        val dx = p1.x - p0.x
        val dy = p1.y - p0.y
        val chord = hypot(dx, dy)
        if (chord < 50f) return null

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var pathLen = 0f
        for (i in points.indices) {
            val p = points[i]
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
            if (i > 0) pathLen += hypot(p.x - points[i - 1].x, p.y - points[i - 1].y)
        }
        val maxDim = max(maxX - minX, maxY - minY)
        if (chord < maxDim * minChordMaxDimRatio) return null
        if (pathLen > chord * maxPathChordRatio) return null

        val ux = dx / chord
        val uy = dy / chord
        val nx = -uy
        val ny = ux

        val sampled = resampleUniformArcLength(points, 48)
        val n = sampled.size

        // Check monotonic progression along the chord (rejects loops / cursive backtracking)
        var fwdU = 0f
        var backU = 0f
        var prevU = 0f
        var maxPosSide = 0f
        var maxNegSide = 0f
        var peakIdx = 0
        var maxAbsSide = 0f
        for (i in 0 until n) {
            val rx = sampled[i].x - p0.x
            val ry = sampled[i].y - p0.y
            val u = rx * ux + ry * uy
            val s = rx * nx + ry * ny
            if (i > 0) {
                val du = u - prevU
                if (du >= 0f) fwdU += du else backU += -du
            }
            prevU = u
            if (s > maxPosSide) maxPosSide = s
            if (s < maxNegSide) maxNegSide = s
            if (abs(s) > maxAbsSide) {
                maxAbsSide = abs(s)
                peakIdx = i
            }
        }
        if (fwdU <= 0f || backU > fwdU * maxBackURatio) return null

        // Single-sided bend check (rejects S-curves, sine waves, and oscillating scribbles)
        val majorSide = max(maxPosSide, -maxNegSide)
        val minorSide = min(maxPosSide, -maxNegSide)
        if (majorSide < max(minBowPx, chord * minBowChordRatio)) return null
        if (minorSide > majorSide * 0.16f) return null

        // Closed-form linear least-squares Quadratic Bezier control point Pc with Newton
        // parameter projection refinement so true geometric perpendicular error is measured.
        val ts = DoubleArray(n) { i -> i.toDouble() / (n - 1).toDouble() }
        var pc = Pt((p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
        if (points.size >= 6) {
            val d0x = -3f * points[0].x + 4f * points[1].x - points[2].x
            val d0y = -3f * points[0].y + 4f * points[1].y - points[2].y
            val last = points.lastIndex
            val d1x = -3f * points[last].x + 4f * points[last - 1].x - points[last - 2].x
            val d1y = -3f * points[last].y + 4f * points[last - 1].y - points[last - 2].y
            val det = d0x * (-d1y) - d0y * (-d1x)
            if (abs(det) > 1e-3f) {
                val rhsX = p1.x - p0.x
                val rhsY = p1.y - p0.y
                val s = (rhsX * (-d1y) - rhsY * (-d1x)) / det
                val r = (d0x * rhsY - d0y * rhsX) / det
                if (s > 0f && r > 0f) {
                    val ix = p0.x + s * d0x
                    val iy = p0.y + s * d0y
                    if (hypot(ix - (p0.x + p1.x) * 0.5f, iy - (p0.y + p1.y) * 0.5f) <= chord * 3.5f) {
                        pc = Pt(ix, iy)
                        for (i in 1 until n - 1) {
                            repeat(4) { ts[i] = projectPointOnQuadBezierT(p0, pc, p1, sampled[i], ts[i]) }
                        }
                    }
                }
            }
        }
        for (iter in 0 until 14) {
            var sumW2 = 0.0
            var sumWRx = 0.0
            var sumWRy = 0.0
            for (i in 1 until n - 1) {
                val t = ts[i].coerceIn(0.01, 0.99)
                val omt = 1.0 - t
                val w = 2.0 * omt * t
                val remX = sampled[i].x - (omt * omt * p0.x + t * t * p1.x)
                val remY = sampled[i].y - (omt * omt * p0.y + t * t * p1.y)
                sumW2 += w * w
                sumWRx += w * remX
                sumWRy += w * remY
            }
            if (sumW2 <= 1e-6) return null
            val nextPc = Pt((sumWRx / sumW2).toFloat(), (sumWRy / sumW2).toFloat())
            val delta = hypot(nextPc.x - pc.x, nextPc.y - pc.y)
            pc = nextPc
            for (i in 1 until n - 1) {
                ts[i] = projectPointOnQuadBezierT(p0, pc, p1, sampled[i], ts[i])
            }
            if (iter >= 2 && delta < 0.05f) break
        }

        val midX = 0.25f * p0.x + 0.50f * pc.x + 0.25f * p1.x
        val midY = 0.25f * p0.y + 0.50f * pc.y + 0.25f * p1.y
        val bowHeight = abs((midX - p0.x) * nx + (midY - p0.y) * ny)
        if (bowHeight < max(minBowPx, chord * minBowChordRatio)) return null

        // Evaluate true geometric Bezier error vs sharp 2-segment V-corner polyline (P0 -> peak -> P1)
        val peakPt = sampled[peakIdx]
        var sumBezSq = 0.0
        var maxBezDist = 0f
        var sumVSq = 0.0
        for (i in 0 until n) {
            val t = ts[i].toFloat().coerceIn(0f, 1f)
            val omt = 1f - t
            val bx = omt * omt * p0.x + 2f * omt * t * pc.x + t * t * p1.x
            val by = omt * omt * p0.y + 2f * omt * t * pc.y + t * t * p1.y
            val dist = hypot(sampled[i].x - bx, sampled[i].y - by)
            if (dist > maxBezDist) maxBezDist = dist
            sumBezSq += (dist * dist).toDouble()

            val dv = if (i <= peakIdx) {
                pointToSegmentDistance(sampled[i].x, sampled[i].y, p0.x, p0.y, peakPt.x, peakPt.y)
            } else {
                pointToSegmentDistance(sampled[i].x, sampled[i].y, peakPt.x, peakPt.y, p1.x, p1.y)
            }
            sumVSq += (dv * dv).toDouble()
        }
        val bezierRms = sqrt(sumBezSq / n.toDouble()).toFloat()
        val vCornerRms = sqrt(sumVSq / n.toDouble()).toFloat()
        val scale = max(bowHeight, chord * 0.25f)
        if (bezierRms / scale > maxNormRms) return null
        if (maxBezDist / scale > maxNormRms * 2.1f) return null
        // Reject sharp V chevrons, checkmarks, and crisp L-corners where two straight legs beat the smooth arc
        if (bezierRms >= vCornerRms * maxCornerRatio) return null

        return QuadBezierFit(
            p0 = p0,
            pc = pc,
            p1 = p1,
            chord = chord,
            bowHeight = bowHeight,
            bezierRms = bezierRms,
            maxDist = maxBezDist,
            vCornerRms = vCornerRms,
        )
    }

    private fun snapArcEndpointsAndSymmetry(p0In: Pt, pcIn: Pt, p1In: Pt): Triple<Pt, Pt, Pt> {
        val rawChord = hypot(p1In.x - p0In.x, p1In.y - p0In.y).coerceAtLeast(1f)
        val rawUx = (p1In.x - p0In.x) / rawChord
        val rawUy = (p1In.y - p0In.y) / rawChord
        val dxC = pcIn.x - p0In.x
        val dyC = pcIn.y - p0In.y
        var uFrac = ((dxC * rawUx + dyC * rawUy) / rawChord).coerceIn(0.15f, 0.85f)
        val bowRatio = (dxC * (-rawUy) + dyC * rawUx) / rawChord
        // Gently center symmetric parabolas / arches when apex is within +/- 14% of chord center
        if (abs(uFrac - 0.5f) <= 0.14f) {
            uFrac = 0.5f
        }

        var x1 = p0In.x
        var y1 = p0In.y
        var x2 = p1In.x
        var y2 = p1In.y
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
        val chord = hypot(x2 - x1, y2 - y1).coerceAtLeast(1f)
        val ux = (x2 - x1) / chord
        val uy = (y2 - y1) / chord
        val pc = Pt(
            x1 + (x2 - x1) * uFrac + (-uy) * (chord * bowRatio),
            y1 + (y2 - y1) * uFrac + ux * (chord * bowRatio),
        )
        return Triple(Pt(x1, y1), pc, Pt(x2, y2))
    }

    /**
     * Recognizes a single-stroke Curved Arrow (smooth quadratic arc shaft + single barb or V-head)
     * and snaps it to a smooth curve terminated by a solid filled arrowhead aligned with the end tangent.
     */
    private fun recognizeCurvedArrow(trimmed: List<Pt>): RecognitionResult? {
        if (trimmed.size < 14) return null
        val start = trimmed.first()
        val end = trimmed.last()

        // Find the sharp turn near the end where the curved shaft transitions into the arrowhead
        val minShaftIdx = max(8, (trimmed.size * 0.42f).toInt())
        val maxShaftIdx = trimmed.lastIndex - 2
        if (minShaftIdx > maxShaftIdx) return null

        var bestSplitIdx = -1
        var bestFit: QuadBezierFit? = null
        var bestScore = Float.MAX_VALUE

        for (k in maxShaftIdx downTo minShaftIdx) {
            val headSegLen = hypot(end.x - trimmed[k].x, end.y - trimmed[k].y)
            // Quick pre-check: arrowhead region cannot span the entire stroke
            if (headSegLen > 240f) continue

            // Check that a genuine sharp bend occurs near index k
            var lookBack = k - 1
            while (lookBack > 0 && hypot(trimmed[k].x - trimmed[lookBack].x, trimmed[k].y - trimmed[lookBack].y) < 6f) {
                lookBack--
            }
            var lookFwd = k + 1
            while (lookFwd < trimmed.lastIndex && hypot(trimmed[lookFwd].x - trimmed[k].x, trimmed[lookFwd].y - trimmed[k].y) < 6f) {
                lookFwd++
            }
            val inDx = trimmed[k].x - trimmed[lookBack].x
            val inDy = trimmed[k].y - trimmed[lookBack].y
            val outDx = trimmed[lookFwd].x - trimmed[k].x
            val outDy = trimmed[lookFwd].y - trimmed[k].y
            val inLen = hypot(inDx, inDy)
            val outLen = hypot(outDx, outDy)
            if (inLen < 4f || outLen < 4f) continue
            val cosTurn = (inDx * outDx + inDy * outDy) / (inLen * outLen)
            if (cosTurn > 0.55f) continue // Smooth continuation, not arrowhead corner

            val candidateShaft = trimmed.subList(0, k + 1)
            val fit = fitSmoothQuadBezier(
                points = candidateShaft,
                minBowPx = 22f,
                minBowChordRatio = 0.10f,
                maxNormRms = 0.14f,
                maxCornerRatio = 0.85f,
            ) ?: continue

            // Arriving unit tangent at shaft tip: 2*(P1 - Pc)
            val tanDx = fit.p1.x - fit.pc.x
            val tanDy = fit.p1.y - fit.pc.y
            val tanLen = hypot(tanDx, tanDy)
            if (tanLen < 8f) continue
            val tux = tanDx / tanLen
            val tuy = tanDy / tanLen

            val arcLen = approximateQuadBezierLength(fit.p0, fit.pc, fit.p1)
            if (arcLen < 75f) continue

            // Identify true apex extending slightly forward along arriving tangent (handles chevron heads)
            var trueTip = trimmed[k]
            var maxFwd = 8f
            val maxCorridor = max(24f, arcLen * 0.22f)
            for (i in k + 1..trimmed.lastIndex) {
                val vx = trimmed[i].x - trimmed[k].x
                val vy = trimmed[i].y - trimmed[k].y
                val fwd = vx * tux + vy * tuy
                val lat = abs(vx * (-tuy) + vy * tux)
                if (fwd > maxFwd && lat <= maxCorridor) {
                    maxFwd = fwd
                    trueTip = trimmed[i]
                }
            }

            if (hypot(end.x - start.x, end.y - start.y) < fit.chord * 0.35f) continue

            var headPathLen = 0f
            var maxDistFromTip = 0f
            var maxDistPt = trueTip
            var minFwdFromTip = 0f
            var minSignedLat = 0f
            var maxSignedLat = 0f
            var maxAbsLat = 0f
            var leftSideBack = false
            var rightSideBack = false

            for (i in k + 1 until trimmed.size) {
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
                val fwd = vx * tux + vy * tuy
                if (fwd < minFwdFromTip) minFwdFromTip = fwd
                val signedLat = vx * (-tuy) + vy * tux
                if (signedLat < minSignedLat) minSignedLat = signedLat
                if (signedLat > maxSignedLat) maxSignedLat = signedLat
                val absLat = abs(signedLat)
                if (absLat > maxAbsLat) maxAbsLat = absLat
                if (signedLat >= 7f && fwd <= -6f) leftSideBack = true
                if (signedLat <= -7f && fwd <= -6f) rightSideBack = true
            }

            if (headPathLen < 18f || headPathLen > arcLen * 1.15f) continue
            if (maxDistFromTip < 15f || maxDistFromTip > arcLen * 0.48f) continue
            if (minFwdFromTip > -10f) continue
            if (maxAbsLat < 8f) continue

            val hasBilateralWings = leftSideBack && rightSideBack &&
                minSignedLat <= -8f && maxSignedLat >= 8f

            if (!hasBilateralWings) {
                val bvx = maxDistPt.x - trueTip.x
                val bvy = maxDistPt.y - trueTip.y
                val backwardComp = -(bvx * tux + bvy * tuy)
                val lateralComp = abs(bvx * (-tuy) + bvy * tux)
                if (backwardComp <= 6f) continue
                val barbAngleDeg = Math.toDegrees(atan2(lateralComp.toDouble(), backwardComp.toDouble()))
                if (barbAngleDeg < 12.0 || barbAngleDeg > 76.0) continue
            }

            val score = fit.bezierRms / max(fit.bowHeight, 1f)
            if (score < bestScore) {
                bestScore = score
                bestSplitIdx = k
                bestFit = fit.copy(p1 = trueTip)
            }
        }

        val finalFit = bestFit ?: return null
        if (bestSplitIdx < 0) return null
        val (p0, pc, p1) = snapArcEndpointsAndSymmetry(finalFit.p0, finalFit.pc, finalFit.p1)
        return RecognitionResult(
            kind = RecognizedKind.CURVED_ARROW,
            points = sampleCurvedArrow(p0, pc, p1),
            arrowTip = p1,
            arcControlPt = pc,
        )
    }

    /**
     * Recognizes clean open smooth curves: parabolas (U / inverted-U), circular arcs,
     * exponential-style curves, and smooth curved connectors.
     */
    private fun recognizeArcOrParabola(
        trimmed: List<Pt>,
        w: Float,
        h: Float,
        pathLen: Float,
    ): RecognitionResult? {
        if (trimmed.size < 10) return null
        if (max(w, h) < 65f || pathLen < 70f) return null
        val fit = fitSmoothQuadBezier(
            points = trimmed,
            minBowPx = 22f,
            minBowChordRatio = 0.10f,
            maxNormRms = 0.165f,
            maxCornerRatio = 0.82f,
            minChordMaxDimRatio = 0.28f,
            maxPathChordRatio = 4.0f,
            maxBackURatio = 0.22f,
        ) ?: return null

        val (p0, pc, p1) = snapArcEndpointsAndSymmetry(fit.p0, fit.pc, fit.p1)
        return RecognitionResult(
            kind = RecognizedKind.ARC,
            points = sampleQuadBezier(p0, pc, p1),
            arcControlPt = pc,
        )
    }

    private fun projectPointOnQuadBezierT(
        p0: Pt,
        pc: Pt,
        p1: Pt,
        q: Pt,
        tInit: Double,
    ): Double {
        val t = tInit.coerceIn(0.0, 1.0)
        val omt = 1.0 - t
        val bx = omt * omt * p0.x + 2.0 * omt * t * pc.x + t * t * p1.x
        val by = omt * omt * p0.y + 2.0 * omt * t * pc.y + t * t * p1.y
        val bpx = 2.0 * (omt * (pc.x - p0.x) + t * (p1.x - pc.x))
        val bpy = 2.0 * (omt * (pc.y - p0.y) + t * (p1.y - pc.y))
        val denom = bpx * bpx + bpy * bpy
        if (denom <= 1e-6) return t
        val step = ((bx - q.x) * bpx + (by - q.y) * bpy) / denom
        return (t - step).coerceIn(0.0, 1.0)
    }

    private fun approximateQuadBezierLength(p0: Pt, pc: Pt, p1: Pt): Float {
        var len = 0f
        var prevX = p0.x
        var prevY = p0.y
        val steps = 20
        for (i in 1..steps) {
            val t = i.toFloat() / steps.toFloat()
            val omt = 1f - t
            val x = omt * omt * p0.x + 2f * omt * t * pc.x + t * t * p1.x
            val y = omt * omt * p0.y + 2f * omt * t * pc.y + t * t * p1.y
            len += hypot(x - prevX, y - prevY)
            prevX = x
            prevY = y
        }
        return len
    }

    fun sampleQuadBezier(p0: Pt, pc: Pt, p1: Pt): List<Pt> {
        val len = approximateQuadBezierLength(p0, pc, p1)
        val steps = (len / 5f).toInt().coerceIn(24, 180)
        return (0..steps).map { i ->
            val t = i.toFloat() / steps.toFloat()
            val omt = 1f - t
            Pt(
                omt * omt * p0.x + 2f * omt * t * pc.x + t * t * p1.x,
                omt * omt * p0.y + 2f * omt * t * pc.y + t * t * p1.y,
            )
        }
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
        // Reject curved arrows whose shaft bows significantly away from the final start -> trueTip axis
        var maxAxisDev = 0f
        for (j in 1..shaftEndIdx) {
            val d = pointToSegmentDistance(trimmed[j].x, trimmed[j].y, start.x, start.y, trueTip.x, trueTip.y)
            if (d > maxAxisDev) maxAxisDev = d
        }
        if (maxAxisDev > max(16f, arrowLen * 0.085f)) return null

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

    private fun appendLinearSegment(
        out: MutableList<Pt>,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        includeFirst: Boolean,
        stepPx: Float = 5f,
        minSteps: Int = 4,
        maxSteps: Int = 140,
    ) {
        val len = hypot(bx - ax, by - ay)
        val steps = (len / stepPx).toInt().coerceIn(minSteps, maxSteps)
        val startIdx = if (includeFirst) 0 else 1
        for (i in startIdx..steps) {
            val t = i.toFloat() / steps.toFloat()
            out += Pt(ax + (bx - ax) * t, ay + (by - ay) * t)
        }
    }

    /**
     * Traces a razor-sharp solid filled triangular arrowhead as one continuous path:
     * crisp outer triangle border + tightly spaced transverse scanlines (~2.2 px apart)
     * so even the thinnest pen renders 100% solid ink on E-Ink and in vector PDF exports.
     */
    private fun appendFilledArrowHead(
        out: MutableList<Pt>,
        head: ArrowHeadGeometry,
        includeFirst: Boolean,
        fromTipToBase: Boolean = false,
    ) {
        val tip = head.tip
        val left = head.leftWing
        val right = head.rightWing
        val base = head.baseCenter
        val headLen = hypot(tip.x - base.x, tip.y - base.y).coerceAtLeast(12f)
        val passes = (headLen / 2.2f).toInt().coerceIn(8, 22)

        if (!fromTipToBase) {
            // Arrive at baseCenter -> outline -> scanlines base-to-tip -> finish at tip
            appendLinearSegment(out, base.x, base.y, left.x, left.y, includeFirst = includeFirst, stepPx = 4f, minSteps = 3, maxSteps = 20)
            appendLinearSegment(out, left.x, left.y, tip.x, tip.y, includeFirst = false, stepPx = 4f, minSteps = 5, maxSteps = 30)
            appendLinearSegment(out, tip.x, tip.y, right.x, right.y, includeFirst = false, stepPx = 4f, minSteps = 5, maxSteps = 30)
            appendLinearSegment(out, right.x, right.y, left.x, left.y, includeFirst = false, stepPx = 4f, minSteps = 4, maxSteps = 24)
            var onLeft = true
            for (k in 1..passes) {
                val s = k.toFloat() / (passes + 1).toFloat()
                val lx = left.x + (tip.x - left.x) * s
                val ly = left.y + (tip.y - left.y) * s
                val rx = right.x + (tip.x - right.x) * s
                val ry = right.y + (tip.y - right.y) * s
                if (onLeft) {
                    appendLinearSegment(out, lx, ly, rx, ry, includeFirst = false, stepPx = 4f, minSteps = 2, maxSteps = 16)
                } else {
                    appendLinearSegment(out, rx, ry, lx, ly, includeFirst = false, stepPx = 4f, minSteps = 2, maxSteps = 16)
                }
                onLeft = !onLeft
            }
            appendLinearSegment(out, out.last().x, out.last().y, tip.x, tip.y, includeFirst = false, stepPx = 4f, minSteps = 2, maxSteps = 10)
        } else {
            // Start at tip -> outline -> scanlines tip-to-base -> exit cleanly at baseCenter
            appendLinearSegment(out, tip.x, tip.y, left.x, left.y, includeFirst = includeFirst, stepPx = 4f, minSteps = 5, maxSteps = 30)
            appendLinearSegment(out, left.x, left.y, right.x, right.y, includeFirst = false, stepPx = 4f, minSteps = 4, maxSteps = 24)
            appendLinearSegment(out, right.x, right.y, tip.x, tip.y, includeFirst = false, stepPx = 4f, minSteps = 5, maxSteps = 30)
            var onLeft = true
            for (k in passes downTo 1) {
                val s = k.toFloat() / (passes + 1).toFloat()
                val lx = left.x + (tip.x - left.x) * s
                val ly = left.y + (tip.y - left.y) * s
                val rx = right.x + (tip.x - right.x) * s
                val ry = right.y + (tip.y - right.y) * s
                if (onLeft) {
                    appendLinearSegment(out, lx, ly, rx, ry, includeFirst = false, stepPx = 4f, minSteps = 2, maxSteps = 16)
                } else {
                    appendLinearSegment(out, rx, ry, lx, ly, includeFirst = false, stepPx = 4f, minSteps = 2, maxSteps = 16)
                }
                onLeft = !onLeft
            }
            appendLinearSegment(out, out.last().x, out.last().y, base.x, base.y, includeFirst = false, stepPx = 4f, minSteps = 2, maxSteps = 12)
        }
    }

    private fun sampleArrow(x1: Float, y1: Float, x2: Float, y2: Float): List<Pt> {
        val head = computeArrowHead(x1, y1, x2, y2)
        val out = mutableListOf<Pt>()
        appendLinearSegment(out, x1, y1, head.baseCenter.x, head.baseCenter.y, includeFirst = true, stepPx = 6f, minSteps = 10, maxSteps = 140)
        appendFilledArrowHead(out, head, includeFirst = false, fromTipToBase = false)
        return out
    }

    fun sampleCurvedArrow(p0: Pt, pc: Pt, p1: Pt): List<Pt> {
        val head = computeCurvedArrowHead(p0, pc, p1)
        val headLen = hypot(head.tip.x - head.baseCenter.x, head.tip.y - head.baseCenter.y)
        val fullCurve = sampleQuadBezier(p0, pc, p1)
        val out = mutableListOf<Pt>()
        var stopIdx = fullCurve.lastIndex
        while (stopIdx > 1 && hypot(fullCurve[stopIdx].x - p1.x, fullCurve[stopIdx].y - p1.y) < headLen * 0.96f) {
            stopIdx--
        }
        for (i in 0..stopIdx) {
            out += fullCurve[i]
        }
        appendLinearSegment(out, out.last().x, out.last().y, head.baseCenter.x, head.baseCenter.y, includeFirst = false, stepPx = 4f, minSteps = 2, maxSteps = 12)
        appendFilledArrowHead(out, head, includeFirst = false, fromTipToBase = false)
        return out
    }

    /**
     * Traces a full 4-quadrant (+) or first-quadrant (L) coordinate system from arbitrary
     * transformed skeleton endpoints as one continuous stroke with fixed-size solid filled arrowheads.
     */
    fun sampleCoordinateAxesFromEndpoints(
        origin: Pt,
        yPosTip: Pt,
        yNegEnd: Pt,
        xPosTip: Pt,
        xNegEnd: Pt,
    ): List<Pt> {
        val yPosLen = hypot(yPosTip.x - origin.x, yPosTip.y - origin.y).coerceAtLeast(24f)
        val xPosLen = hypot(xPosTip.x - origin.x, xPosTip.y - origin.y).coerceAtLeast(24f)
        val yHead = computeArrowHead(yPosTip.x - origin.x, yPosTip.y - origin.y, yPosTip.x, yPosTip.y, yPosLen)
        val xHead = computeArrowHead(xPosTip.x - origin.x, xPosTip.y - origin.y, xPosTip.x, xPosTip.y, xPosLen)
        val out = mutableListOf<Pt>()
        // 1. +Y solid arrowhead (tip -> base)
        appendFilledArrowHead(out, yHead, includeFirst = true, fromTipToBase = true)
        val hasNegY = hypot(yNegEnd.x - origin.x, yNegEnd.y - origin.y) > 2f
        if (hasNegY) {
            appendLinearSegment(out, yHead.baseCenter.x, yHead.baseCenter.y, yNegEnd.x, yNegEnd.y, includeFirst = false, stepPx = 6f, minSteps = 12, maxSteps = 180)
            appendLinearSegment(out, yNegEnd.x, yNegEnd.y, origin.x, origin.y, includeFirst = false, stepPx = 6f, minSteps = 8, maxSteps = 120)
        } else {
            appendLinearSegment(out, yHead.baseCenter.x, yHead.baseCenter.y, origin.x, origin.y, includeFirst = false, stepPx = 6f, minSteps = 10, maxSteps = 140)
        }
        val hasNegX = hypot(xNegEnd.x - origin.x, xNegEnd.y - origin.y) > 2f
        if (hasNegX) {
            appendLinearSegment(out, origin.x, origin.y, xNegEnd.x, xNegEnd.y, includeFirst = false, stepPx = 6f, minSteps = 8, maxSteps = 120)
            appendLinearSegment(out, xNegEnd.x, xNegEnd.y, xHead.baseCenter.x, xHead.baseCenter.y, includeFirst = false, stepPx = 6f, minSteps = 12, maxSteps = 180)
        } else {
            appendLinearSegment(out, origin.x, origin.y, xHead.baseCenter.x, xHead.baseCenter.y, includeFirst = false, stepPx = 6f, minSteps = 10, maxSteps = 140)
        }
        // 4. +X solid arrowhead (base -> tip)
        appendFilledArrowHead(out, xHead, includeFirst = false, fromTipToBase = false)
        return out
    }

    /**
     * Traces a full 4-quadrant (+) coordinate system centered at origin (ox, oy) as one continuous
     * stroke with solid filled arrowheads pointing UP (+Y) and RIGHT (+X) and zero jump lines.
     */
    private fun sampleCoordinateAxes(
        ox: Float,
        oy: Float,
        xPosLen: Float,
        yPosLen: Float,
        xNegLen: Float = xPosLen,
        yNegLen: Float = yPosLen,
    ): List<Pt> = sampleCoordinateAxesFromEndpoints(
        origin = Pt(ox, oy),
        yPosTip = Pt(ox, oy - yPosLen),
        yNegEnd = Pt(ox, oy + yNegLen),
        xPosTip = Pt(ox + xPosLen, oy),
        xNegEnd = Pt(ox - xNegLen, oy),
    )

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
