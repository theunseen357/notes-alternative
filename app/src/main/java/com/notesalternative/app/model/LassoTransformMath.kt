package com.notesalternative.app.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure geometry helpers for Lasso & Image rotation and horizontal/vertical flipping.
 * Kept Android-free so every edge case can be verified directly in fast JVM unit tests.
 */
object LassoTransformMath {

    data class RectBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
    }

    /**
     * Rotates point ([x], [y]) around pivot ([cx], [cy]) by [angleDeg] clockwise in screen/page
     * coordinates (+X right, +Y down) — matching Android View.rotation and Matrix.postRotate.
     */
    fun rotatePoint(
        x: Float,
        y: Float,
        cx: Float,
        cy: Float,
        angleDeg: Float,
    ): Pair<Float, Float> {
        val rad = Math.toRadians(angleDeg.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val dx = x - cx
        val dy = y - cy
        return (cx + dx * cosA - dy * sinA) to (cy + dx * sinA + dy * cosA)
    }

    /** Mirrors ([x], [y]) horizontally across vertical axis x = [cx]. */
    fun flipPointHorizontal(x: Float, y: Float, cx: Float): Pair<Float, Float> {
        return (2f * cx - x) to y
    }

    /** Mirrors ([x], [y]) vertically across horizontal axis y = [cy]. */
    fun flipPointVertical(x: Float, y: Float, cy: Float): Pair<Float, Float> {
        return x to (2f * cy - y)
    }

    /** Normalizes any angle in degrees into (-180, 180]. */
    fun normalizeAngleDeg(angleDeg: Float): Float {
        var a = angleDeg % 360f
        if (a > 180f) a -= 360f
        if (a <= -180f) a += 360f
        return if (a == -0f) 0f else a
    }

    /**
     * Normalizes [rawAngleDeg] and gently snaps to exact cardinal angles (0°, 90°, -90°, 180°)
     * when within [snapThresholdDeg], making straightening handwritten notes effortless.
     */
    fun snapRotationAngle(rawAngleDeg: Float, snapThresholdDeg: Float = 5f): Float {
        val norm = normalizeAngleDeg(rawAngleDeg)
        val cardinals = floatArrayOf(0f, 90f, -90f, 180f, -180f)
        for (c in cardinals) {
            if (abs(norm - c) <= snapThresholdDeg) {
                return if (c == -180f) 180f else c
            }
        }
        return norm
    }

    /**
     * Computes the axis-aligned page bounds of an image after rotating the selection group around
     * ([groupPivotX], [groupPivotY]) by [angleDeg] clockwise. Matches Bitmap.createBitmap(rotMatrix)
     * bounding expansion so rotated images maintain 1:1 aspect ratio with zero stretching.
     */
    fun computeRotatedImageBounds(
        imgLeft: Float,
        imgTop: Float,
        imgWidth: Float,
        imgHeight: Float,
        groupPivotX: Float,
        groupPivotY: Float,
        angleDeg: Float,
    ): RectBounds {
        val icx = imgLeft + imgWidth * 0.5f
        val icy = imgTop + imgHeight * 0.5f
        val (newIcx, newIcy) = rotatePoint(icx, icy, groupPivotX, groupPivotY, angleDeg)
        val rad = Math.toRadians(angleDeg.toDouble())
        val absCos = abs(cos(rad)).toFloat()
        val absSin = abs(sin(rad)).toFloat()
        val newW = (imgWidth * absCos + imgHeight * absSin).coerceAtLeast(48f)
        val newH = (imgWidth * absSin + imgHeight * absCos).coerceAtLeast(48f)
        return RectBounds(
            left = newIcx - newW * 0.5f,
            top = newIcy - newH * 0.5f,
            right = newIcx + newW * 0.5f,
            bottom = newIcy + newH * 0.5f,
        )
    }

    /**
     * Computes the page bounds of an image after mirroring the selection group horizontally
     * or vertically around ([groupCenterX], [groupCenterY]).
     */
    fun computeFlippedImageBounds(
        imgLeft: Float,
        imgTop: Float,
        imgWidth: Float,
        imgHeight: Float,
        groupCenterX: Float,
        groupCenterY: Float,
        horizontal: Boolean,
    ): RectBounds {
        val icx = imgLeft + imgWidth * 0.5f
        val icy = imgTop + imgHeight * 0.5f
        val (newIcx, newIcy) = if (horizontal) {
            flipPointHorizontal(icx, icy, groupCenterX)
        } else {
            flipPointVertical(icx, icy, groupCenterY)
        }
        return RectBounds(
            left = newIcx - imgWidth * 0.5f,
            top = newIcy - imgHeight * 0.5f,
            right = newIcx + imgWidth * 0.5f,
            bottom = newIcy + imgHeight * 0.5f,
        )
    }

    data class FloatingBarPosition(
        val leftPx: Int,
        val topPx: Int,
        val placedBelow: Boolean,
    )

    /**
     * Anchors the floating Lasso action bar centered ABOVE the active selection bounding box.
     *  - If placing above would clip past [minTopPx] (top edge / split strip), flips BELOW the selection.
     *  - If placing below would also clip past the bottom edge (e.g. full-page selection), clamps inside
     *    the visible vertical range `[minTopPx, maxTopPx]` so the bar is always fully reachable.
     *  - Shifts horizontally left/right so the bar never clips past `[edgeMarginPx, containerWidth - edgeMarginPx]`.
     */
    fun computeFloatingBarPosition(
        selectionLeft: Float,
        selectionTop: Float,
        selectionRight: Float,
        selectionBottom: Float,
        barWidth: Int,
        barHeight: Int,
        containerWidth: Int,
        containerHeight: Int,
        minTopPx: Int,
        edgeMarginPx: Int,
        aboveClearancePx: Int,
        belowClearancePx: Int,
    ): FloatingBarPosition {
        val safeBarW = barWidth.coerceAtLeast(1)
        val safeBarH = barHeight.coerceAtLeast(1)
        val maxLeft = (containerWidth - safeBarW - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val selCenterX = (selectionLeft + selectionRight) * 0.5f
        val desiredLeft = (selCenterX - safeBarW * 0.5f).roundToInt()
        val leftPx = desiredLeft.coerceIn(edgeMarginPx, maxLeft)

        val maxTop = (containerHeight - safeBarH - edgeMarginPx).coerceAtLeast(minTopPx)
        val aboveTop = (selectionTop - aboveClearancePx - safeBarH).roundToInt()
        val belowTop = (selectionBottom + belowClearancePx).roundToInt()

        return when {
            aboveTop >= minTopPx -> FloatingBarPosition(
                leftPx = leftPx,
                topPx = aboveTop.coerceAtMost(maxTop),
                placedBelow = false,
            )
            belowTop <= maxTop -> FloatingBarPosition(
                leftPx = leftPx,
                topPx = belowTop.coerceAtLeast(minTopPx),
                placedBelow = true,
            )
            else -> {
                // Full-height selection touches both top and bottom edges: dock cleanly at top inside viewport
                FloatingBarPosition(
                    leftPx = leftPx,
                    topPx = minTopPx.coerceAtMost(maxTop),
                    placedBelow = false,
                )
            }
        }
    }

    /**
     * Determines whether an item spanning vertical page interval `[itemTop, itemBottom]` should
     * move during a vertical Push/Insert Space operation starting at [cutY].
     * Uses midpoint >= cutY (or top within 6 px below cutY) so the line right below the cut moves
     * cleanly without grabbing the line immediately above it.
     */
    fun isBelowPushSpaceCutLine(
        itemTop: Float,
        itemBottom: Float,
        cutY: Float,
    ): Boolean {
        val midY = (itemTop + itemBottom) * 0.5f
        return midY >= cutY || itemTop >= (cutY - 6f)
    }

    /**
     * Formats a vertical Push Space displacement [dyPagePx] into crisp millimeters on an ISO A4
     * sheet (`297 mm` tall) for the live E-Ink gap badge.
     */
    fun formatPushSpaceDeltaLabel(
        dyPagePx: Float,
        pageHeightPx: Float = 2480f,
    ): String {
        val safeH = pageHeightPx.coerceAtLeast(100f)
        val mm = ((dyPagePx / safeH) * 297f).roundToInt()
        return when {
            mm > 0 -> "+$mm mm"
            mm < 0 -> "$mm mm"
            else -> "0 mm"
        }
    }

    const val MIN_EDGE_HANDLE_SPAN_PX = 96f

    enum class SelectionHitZone {
        NONE,
        MOVE,
        RESIZE_TL,
        RESIZE_TR,
        RESIZE_BL,
        RESIZE_BR,
        RESIZE_TOP,
        RESIZE_BOTTOM,
        RESIZE_LEFT,
        RESIZE_RIGHT,
        ROTATE,
        BLOCKED_HANDLE,
    }

    /**
     * Computes independent `(scaleX, scaleY)` for dragging one of the 4 edge midpoint handles
     * while keeping the opposite edge anchored. Clamps the resulting span to [minSpanPx] and
     * scale factor to `[minScale, maxScale]` so dragging past the opposite edge never inverts
     * or collapses the shape.
     */
    fun computeEdgeStretchScale(
        zone: SelectionHitZone,
        pointerPageX: Float,
        pointerPageY: Float,
        origLeft: Float,
        origTop: Float,
        origRight: Float,
        origBottom: Float,
        minSpanPx: Float = 28f,
        minScale: Float = 0.12f,
        maxScale: Float = 8.0f,
    ): Pair<Float, Float> {
        val origW = (origRight - origLeft).coerceAtLeast(minSpanPx)
        val origH = (origBottom - origTop).coerceAtLeast(minSpanPx)
        return when (zone) {
            SelectionHitZone.RESIZE_RIGHT -> {
                val curW = (pointerPageX - origLeft).coerceAtLeast(minSpanPx)
                (curW / origW).coerceIn(minScale, maxScale) to 1f
            }
            SelectionHitZone.RESIZE_LEFT -> {
                val curW = (origRight - pointerPageX).coerceAtLeast(minSpanPx)
                (curW / origW).coerceIn(minScale, maxScale) to 1f
            }
            SelectionHitZone.RESIZE_BOTTOM -> {
                val curH = (pointerPageY - origTop).coerceAtLeast(minSpanPx)
                1f to (curH / origH).coerceIn(minScale, maxScale)
            }
            SelectionHitZone.RESIZE_TOP -> {
                val curH = (origBottom - pointerPageY).coerceAtLeast(minSpanPx)
                1f to (curH / origH).coerceIn(minScale, maxScale)
            }
            else -> 1f to 1f
        }
    }

    /**
     * Resolves which interactive zone of an active Lasso selection box was touched at screen
     * coordinates ([sx], [sy]).
     *
     * - When [allowResizeAndRotate] is `true` (EMR stylus / eraser): rotation handle, 4 corner
     *   proportional resize handles, optional 4 side-edge stretch handles (when [allowEdgeStretch]
     *   is `true` and the corresponding side span is at least [minEdgeHandleSpanPx]), and interior
     *   move are resolved using nearest-handle priority so adjacent handles never conflict.
     * - When [allowResizeAndRotate] is `false` (finger touch): ONLY moving is allowed. Touching
     *   inside the box (including a comfortable [fingerMoveEdgeSlop] halo around edges/corners so
     *   small selections are effortless to drag with a fingertip) resolves to [SelectionHitZone.MOVE].
     *   Touching the outer rotation handle or outer resize handle halo resolves to
     *   [SelectionHitZone.BLOCKED_HANDLE] so fingers never resize, stretch, rotate, or accidentally
     *   dismiss the selection; tapping empty paper outside returns [SelectionHitZone.NONE].
     */
    fun hitTestSelectionBounds(
        sx: Float,
        sy: Float,
        boxLeft: Float,
        boxTop: Float,
        boxRight: Float,
        boxBottom: Float,
        rotateHandleX: Float,
        rotateHandleY: Float,
        handleHitRadius: Float,
        allowResizeAndRotate: Boolean,
        fingerMoveEdgeSlop: Float = 24f,
        allowEdgeStretch: Boolean = false,
        minEdgeHandleSpanPx: Float = MIN_EDGE_HANDLE_SPAN_PX,
    ): SelectionHitZone {
        val boxW = (boxRight - boxLeft).coerceAtLeast(0f)
        val boxH = (boxBottom - boxTop).coerceAtLeast(0f)
        val cx = (boxLeft + boxRight) * 0.5f
        val cy = (boxTop + boxBottom) * 0.5f
        val showTopBottomEdges = allowEdgeStretch && boxW >= minEdgeHandleSpanPx
        val showLeftRightEdges = allowEdgeStretch && boxH >= minEdgeHandleSpanPx

        val distRotate = hypot(sx - rotateHandleX, sy - rotateHandleY)
        val distTl = hypot(sx - boxLeft, sy - boxTop)
        val distTr = hypot(sx - boxRight, sy - boxTop)
        val distBl = hypot(sx - boxLeft, sy - boxBottom)
        val distBr = hypot(sx - boxRight, sy - boxBottom)

        val tbHitRadius = minOf(handleHitRadius, boxW * 0.38f)
        val lrHitRadius = minOf(handleHitRadius, boxH * 0.38f)
        val distTop = if (showTopBottomEdges) hypot(sx - cx, sy - boxTop) else Float.MAX_VALUE
        val distBottom = if (showTopBottomEdges) hypot(sx - cx, sy - boxBottom) else Float.MAX_VALUE
        val distLeft = if (showLeftRightEdges) hypot(sx - boxLeft, sy - cy) else Float.MAX_VALUE
        val distRight = if (showLeftRightEdges) hypot(sx - boxRight, sy - cy) else Float.MAX_VALUE

        if (allowResizeAndRotate) {
            var bestZone = SelectionHitZone.NONE
            var bestDist = Float.MAX_VALUE
            fun consider(zone: SelectionHitZone, dist: Float, radius: Float) {
                if (dist <= radius && dist < bestDist) {
                    bestDist = dist
                    bestZone = zone
                }
            }
            consider(SelectionHitZone.ROTATE, distRotate, handleHitRadius)
            consider(SelectionHitZone.RESIZE_TL, distTl, handleHitRadius)
            consider(SelectionHitZone.RESIZE_TR, distTr, handleHitRadius)
            consider(SelectionHitZone.RESIZE_BL, distBl, handleHitRadius)
            consider(SelectionHitZone.RESIZE_BR, distBr, handleHitRadius)
            if (showTopBottomEdges) {
                consider(SelectionHitZone.RESIZE_TOP, distTop, tbHitRadius)
                consider(SelectionHitZone.RESIZE_BOTTOM, distBottom, tbHitRadius)
            }
            if (showLeftRightEdges) {
                consider(SelectionHitZone.RESIZE_LEFT, distLeft, lrHitRadius)
                consider(SelectionHitZone.RESIZE_RIGHT, distRight, lrHitRadius)
            }
            if (bestZone != SelectionHitZone.NONE) return bestZone
            if (sx in boxLeft..boxRight && sy in boxTop..boxBottom) return SelectionHitZone.MOVE
            return SelectionHitZone.NONE
        }

        val slop = fingerMoveEdgeSlop.coerceAtLeast(0f)
        if (sx in (boxLeft - slop)..(boxRight + slop) &&
            sy in (boxTop - slop)..(boxBottom + slop)
        ) {
            return SelectionHitZone.MOVE
        }
        val hitAnyHandle = distRotate <= handleHitRadius ||
            distTl <= handleHitRadius ||
            distTr <= handleHitRadius ||
            distBl <= handleHitRadius ||
            distBr <= handleHitRadius ||
            (showTopBottomEdges && (distTop <= tbHitRadius || distBottom <= tbHitRadius)) ||
            (showLeftRightEdges && (distLeft <= lrHitRadius || distRight <= lrHitRadius))
        if (hitAnyHandle) {
            return SelectionHitZone.BLOCKED_HANDLE
        }
        return SelectionHitZone.NONE
    }

    /**
     * Guards taps outside an active Lasso selection so raw E-Ink drawing is never re-enabled
     * on ACTION_DOWN while the stylus tip is still pressing the glass (preventing stray ink dots).
     */
    class OutsideTapExitGate {
        var pending: Boolean = false
            private set
        var pointerId: Int = -1
            private set

        fun armOnDown(activePointerId: Int) {
            pending = true
            pointerId = activePointerId
        }

        fun onPointerUp(liftedPointerId: Int): Boolean {
            if (!pending || liftedPointerId != pointerId) return false
            reset()
            return true
        }

        fun onUpOrCancel(): Boolean {
            if (!pending) return false
            reset()
            return true
        }

        fun reset() {
            pending = false
            pointerId = -1
        }
    }
}
