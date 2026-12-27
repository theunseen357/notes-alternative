package com.inkcraft.onyx.model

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

    enum class SelectionHitZone {
        NONE,
        MOVE,
        RESIZE_TL,
        RESIZE_TR,
        RESIZE_BL,
        RESIZE_BR,
        ROTATE,
        BLOCKED_HANDLE,
    }

    /**
     * Resolves which interactive zone of an active Lasso selection box was touched at screen
     * coordinates ([sx], [sy]).
     *
     * - When [allowResizeAndRotate] is `true` (EMR stylus / eraser): rotation handle, 4 corner
     *   resize handles, and interior move all work as usual.
     * - When [allowResizeAndRotate] is `false` (finger touch): ONLY moving is allowed. Touching
     *   inside the box (including a comfortable [fingerMoveEdgeSlop] halo around edges/corners so
     *   small selections are effortless to drag with a fingertip) resolves to [SelectionHitZone.MOVE].
     *   Touching the outer rotation handle or outer corner handle halo resolves to
     *   [SelectionHitZone.BLOCKED_HANDLE] so fingers never resize, rotate, or accidentally dismiss
     *   the selection; tapping empty paper outside returns [SelectionHitZone.NONE].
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
    ): SelectionHitZone {
        val hitRotate = hypot(sx - rotateHandleX, sy - rotateHandleY) <= handleHitRadius
        val hitTl = hypot(sx - boxLeft, sy - boxTop) <= handleHitRadius
        val hitTr = hypot(sx - boxRight, sy - boxTop) <= handleHitRadius
        val hitBl = hypot(sx - boxLeft, sy - boxBottom) <= handleHitRadius
        val hitBr = hypot(sx - boxRight, sy - boxBottom) <= handleHitRadius

        if (allowResizeAndRotate) {
            return when {
                hitRotate -> SelectionHitZone.ROTATE
                hitTl -> SelectionHitZone.RESIZE_TL
                hitTr -> SelectionHitZone.RESIZE_TR
                hitBl -> SelectionHitZone.RESIZE_BL
                hitBr -> SelectionHitZone.RESIZE_BR
                sx in boxLeft..boxRight && sy in boxTop..boxBottom -> SelectionHitZone.MOVE
                else -> SelectionHitZone.NONE
            }
        }

        val slop = fingerMoveEdgeSlop.coerceAtLeast(0f)
        if (sx in (boxLeft - slop)..(boxRight + slop) &&
            sy in (boxTop - slop)..(boxBottom + slop)
        ) {
            return SelectionHitZone.MOVE
        }
        if (hitRotate || hitTl || hitTr || hitBl || hitBr) {
            return SelectionHitZone.BLOCKED_HANDLE
        }
        return SelectionHitZone.NONE
    }
}
