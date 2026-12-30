package com.notesalternative.app

import com.notesalternative.app.model.LassoTransformMath
import com.notesalternative.app.model.PalmRejectionGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class LassoTransformMathTest {

    @Test
    fun rotatePoint90And180ClockwiseExact() {
        val (rx90, ry90) = LassoTransformMath.rotatePoint(110f, 100f, 100f, 100f, 90f)
        assertEquals(100f, rx90, 0.01f)
        assertEquals(110f, ry90, 0.01f)

        val (rx180, ry180) = LassoTransformMath.rotatePoint(110f, 120f, 100f, 100f, 180f)
        assertEquals(90f, rx180, 0.01f)
        assertEquals(80f, ry180, 0.01f)

        val (rxNeg90, ryNeg90) = LassoTransformMath.rotatePoint(110f, 100f, 100f, 100f, -90f)
        assertEquals(100f, rxNeg90, 0.01f)
        assertEquals(90f, ryNeg90, 0.01f)
    }

    @Test
    fun flipPointHorizontalAndVerticalExact() {
        val (fx, fy) = LassoTransformMath.flipPointHorizontal(130f, 240f, 100f)
        assertEquals(70f, fx, 0.001f)
        assertEquals(240f, fy, 0.001f)

        val (vx, vy) = LassoTransformMath.flipPointVertical(130f, 240f, 200f)
        assertEquals(130f, vx, 0.001f)
        assertEquals(160f, vy, 0.001f)
    }

    @Test
    fun snapRotationAngleSnapsNearCardinalsAndPreservesFreeAngles() {
        assertEquals(0f, LassoTransformMath.snapRotationAngle(3.5f), 0.001f)
        assertEquals(0f, LassoTransformMath.snapRotationAngle(-4.9f), 0.001f)
        assertEquals(90f, LassoTransformMath.snapRotationAngle(87f), 0.001f)
        assertEquals(-90f, LassoTransformMath.snapRotationAngle(-93f), 0.001f)
        assertEquals(180f, LassoTransformMath.snapRotationAngle(177f), 0.001f)
        assertEquals(180f, LassoTransformMath.snapRotationAngle(-178f), 0.001f)
        assertEquals(37f, LassoTransformMath.snapRotationAngle(37f), 0.001f)
        assertEquals(-45f, LassoTransformMath.snapRotationAngle(315f), 0.001f)
    }

    @Test
    fun rotatedImageBoundsSwapAt90AndExpandAt45WithoutDistortion() {
        val r90 = LassoTransformMath.computeRotatedImageBounds(
            imgLeft = 100f,
            imgTop = 200f,
            imgWidth = 300f,
            imgHeight = 120f,
            groupPivotX = 250f,
            groupPivotY = 260f,
            angleDeg = 90f,
        )
        assertEquals(120f, r90.width, 0.05f)
        assertEquals(300f, r90.height, 0.05f)
        assertEquals(250f, r90.centerX, 0.05f)
        assertEquals(260f, r90.centerY, 0.05f)

        val r45 = LassoTransformMath.computeRotatedImageBounds(
            imgLeft = 0f,
            imgTop = 0f,
            imgWidth = 100f,
            imgHeight = 100f,
            groupPivotX = 50f,
            groupPivotY = 50f,
            angleDeg = 45f,
        )
        val diag = 100f * sqrt(2f)
        assertEquals(diag, r45.width, 0.1f)
        assertEquals(diag, r45.height, 0.1f)
    }

    @Test
    fun flippedImageBoundsMirrorAroundGroupCenter() {
        val flippedH = LassoTransformMath.computeFlippedImageBounds(
            imgLeft = 100f,
            imgTop = 200f,
            imgWidth = 100f,
            imgHeight = 80f,
            groupCenterX = 300f,
            groupCenterY = 240f,
            horizontal = true,
        )
        // Original center = 150 -> mirrored across 300 = 450 -> left = 400, right = 500
        assertEquals(400f, flippedH.left, 0.01f)
        assertEquals(500f, flippedH.right, 0.01f)
        assertEquals(200f, flippedH.top, 0.01f)
        assertEquals(280f, flippedH.bottom, 0.01f)

        val flippedV = LassoTransformMath.computeFlippedImageBounds(
            imgLeft = 100f,
            imgTop = 200f,
            imgWidth = 100f,
            imgHeight = 80f,
            groupCenterX = 150f,
            groupCenterY = 400f,
            horizontal = false,
        )
        // Original centerY = 240 -> mirrored across 400 = 560 -> top = 520, bottom = 600
        assertEquals(100f, flippedV.left, 0.01f)
        assertEquals(520f, flippedV.top, 0.01f)
        assertEquals(600f, flippedV.bottom, 0.01f)
    }

    @Test
    fun floatingLassoBarPlacesAboveSelectionAndFlipsOrShiftsAtEdges() {
        // 1. Mid-page selection -> centered directly ABOVE selection
        val mid = LassoTransformMath.computeFloatingBarPosition(
            selectionLeft = 600f,
            selectionTop = 800f,
            selectionRight = 1000f,
            selectionBottom = 1100f,
            barWidth = 700,
            barHeight = 96,
            containerWidth = 1754,
            containerHeight = 2480,
            minTopPx = 16,
            edgeMarginPx = 20,
            aboveClearancePx = 94,
            belowClearancePx = 42,
        )
        assertEquals(false, mid.placedBelow)
        assertEquals(450, mid.leftPx) // centerX=800 -> 800 - 350 = 450
        assertEquals(610, mid.topPx)  // 800 - 94 - 96 = 610

        // 2. Selection near TOP edge -> flips cleanly BELOW selection
        val nearTop = LassoTransformMath.computeFloatingBarPosition(
            selectionLeft = 700f,
            selectionTop = 60f,
            selectionRight = 1000f,
            selectionBottom = 260f,
            barWidth = 700,
            barHeight = 96,
            containerWidth = 1754,
            containerHeight = 2480,
            minTopPx = 16,
            edgeMarginPx = 20,
            aboveClearancePx = 42,
            belowClearancePx = 94,
        )
        assertEquals(true, nearTop.placedBelow)
        assertEquals(354, nearTop.topPx) // 260 + 94

        // 3. Selection at LEFT edge -> shifts right to edgeMarginPx
        val nearLeft = LassoTransformMath.computeFloatingBarPosition(
            selectionLeft = 30f,
            selectionTop = 900f,
            selectionRight = 180f,
            selectionBottom = 1100f,
            barWidth = 700,
            barHeight = 96,
            containerWidth = 1754,
            containerHeight = 2480,
            minTopPx = 16,
            edgeMarginPx = 20,
            aboveClearancePx = 94,
            belowClearancePx = 42,
        )
        assertEquals(false, nearLeft.placedBelow)
        assertEquals(20, nearLeft.leftPx)

        // 4. Selection at TOP-RIGHT corner -> flips BELOW AND shifts left inside right edge
        val topRight = LassoTransformMath.computeFloatingBarPosition(
            selectionLeft = 1520f,
            selectionTop = 40f,
            selectionRight = 1720f,
            selectionBottom = 220f,
            barWidth = 700,
            barHeight = 96,
            containerWidth = 1754,
            containerHeight = 2480,
            minTopPx = 16,
            edgeMarginPx = 20,
            aboveClearancePx = 42,
            belowClearancePx = 94,
        )
        assertEquals(true, topRight.placedBelow)
        assertEquals(1754 - 700 - 20, topRight.leftPx)
        assertEquals(314, topRight.topPx)

        // 5. Full-page selection hitting BOTH top & bottom -> stays clamped safely on-screen
        val huge = LassoTransformMath.computeFloatingBarPosition(
            selectionLeft = 100f,
            selectionTop = 20f,
            selectionRight = 1650f,
            selectionBottom = 2460f,
            barWidth = 700,
            barHeight = 96,
            containerWidth = 1754,
            containerHeight = 2480,
            minTopPx = 16,
            edgeMarginPx = 20,
            aboveClearancePx = 94,
            belowClearancePx = 94,
        )
        assertEquals(16, huge.topPx)
    }

    @Test
    fun stylusHitTestAllowsMoveResizeAndRotate() {
        val boxL = 300f
        val boxT = 500f
        val boxR = 700f
        val boxB = 800f
        val rotX = 500f
        val rotY = boxT - 52f
        val r = 56f

        assertEquals(
            LassoTransformMath.SelectionHitZone.ROTATE,
            LassoTransformMath.hitTestSelectionBounds(rotX, rotY, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_TL,
            LassoTransformMath.hitTestSelectionBounds(boxL, boxT, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_TR,
            LassoTransformMath.hitTestSelectionBounds(boxR, boxT, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_BL,
            LassoTransformMath.hitTestSelectionBounds(boxL, boxB, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_BR,
            LassoTransformMath.hitTestSelectionBounds(boxR, boxB, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.MOVE,
            LassoTransformMath.hitTestSelectionBounds(500f, 650f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.NONE,
            LassoTransformMath.hitTestSelectionBounds(100f, 100f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true),
        )
    }

    @Test
    fun fingerHitTestAllowsMoveOnlyAndBlocksResizeAndRotate() {
        val boxL = 300f
        val boxT = 500f
        val boxR = 700f
        val boxB = 800f
        val rotX = 500f
        val rotY = boxT - 52f
        val r = 56f

        // Interior moves cleanly
        assertEquals(
            LassoTransformMath.SelectionHitZone.MOVE,
            LassoTransformMath.hitTestSelectionBounds(500f, 650f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = false),
        )
        // Touching any corner or within fingertip slop moves cleanly instead of resizing
        assertEquals(
            LassoTransformMath.SelectionHitZone.MOVE,
            LassoTransformMath.hitTestSelectionBounds(boxL, boxT, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = false),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.MOVE,
            LassoTransformMath.hitTestSelectionBounds(boxR + 18f, boxB + 18f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = false),
        )
        // Touching the rotation handle or outer resize halo never rotates, resizes, or dismisses selection
        assertEquals(
            LassoTransformMath.SelectionHitZone.BLOCKED_HANDLE,
            LassoTransformMath.hitTestSelectionBounds(rotX, rotY, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = false),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.BLOCKED_HANDLE,
            LassoTransformMath.hitTestSelectionBounds(boxL - 35f, boxT - 35f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = false),
        )
        // Tapping empty paper outside selection exits cleanly
        assertEquals(
            LassoTransformMath.SelectionHitZone.NONE,
            LassoTransformMath.hitTestSelectionBounds(100f, 100f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = false),
        )
    }

    @Test
    fun fingerLassoStylusPalmGuardBlocksActiveStylusAndAllowsCleanFinger() {
        // Blocked while stylus touches glass
        assertTrue(
            PalmRejectionGuard.isFingerLassoBlockedByStylus(
                nowMs = 5_000L,
                stylusTouching = true,
                stylusHovering = true,
                lastStylusTouchMs = 5_000L,
                lastStylusHoverMs = 5_000L,
            ),
        )
        // Blocked while stylus actively hovers
        assertTrue(
            PalmRejectionGuard.isFingerLassoBlockedByStylus(
                nowMs = 5_200L,
                stylusTouching = false,
                stylusHovering = true,
                lastStylusTouchMs = 1_000L,
                lastStylusHoverMs = 5_100L,
            ),
        )
        // Auto-expires stale hover if driver dropped ACTION_HOVER_EXIT
        assertFalse(
            PalmRejectionGuard.isFingerLassoBlockedByStylus(
                nowMs = 6_000L,
                stylusTouching = false,
                stylusHovering = true,
                lastStylusTouchMs = 1_000L,
                lastStylusHoverMs = 5_100L,
            ),
        )
        // Blocked within 260ms after stylus lift, allowed right after
        assertTrue(
            PalmRejectionGuard.isFingerLassoBlockedByStylus(
                nowMs = 5_200L,
                stylusTouching = false,
                stylusHovering = false,
                lastStylusTouchMs = 5_000L,
                lastStylusHoverMs = 5_000L,
            ),
        )
        assertFalse(
            PalmRejectionGuard.isFingerLassoBlockedByStylus(
                nowMs = 5_300L,
                stylusTouching = false,
                stylusHovering = false,
                lastStylusTouchMs = 5_000L,
                lastStylusHoverMs = 5_000L,
            ),
        )
        // Immediately allowed after clearing touch cooldown when stylus is away
        assertFalse(
            PalmRejectionGuard.isFingerLassoBlockedByStylus(
                nowMs = 5_050L,
                stylusTouching = false,
                stylusHovering = false,
                lastStylusTouchMs = 0L,
                lastStylusHoverMs = 0L,
            ),
        )
    }

    @Test
    fun edgeStretchHandlesHitTestCleanlyAndKeepRotateAndFingerSafe() {
        val boxL = 300f
        val boxT = 500f
        val boxR = 700f
        val boxB = 800f
        val rotX = 500f
        val rotY = boxT - 64f
        val r = 56f

        // Stylus hits all 4 edge midpoint stretch pills cleanly
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_TOP,
            LassoTransformMath.hitTestSelectionBounds(500f, boxT, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true, allowEdgeStretch = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_BOTTOM,
            LassoTransformMath.hitTestSelectionBounds(500f, boxB, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true, allowEdgeStretch = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_LEFT,
            LassoTransformMath.hitTestSelectionBounds(boxL, 650f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true, allowEdgeStretch = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_RIGHT,
            LassoTransformMath.hitTestSelectionBounds(boxR, 650f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true, allowEdgeStretch = true),
        )
        // Rotate handle stays cleanly separated above the top edge pill
        assertEquals(
            LassoTransformMath.SelectionHitZone.ROTATE,
            LassoTransformMath.hitTestSelectionBounds(rotX, rotY, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true, allowEdgeStretch = true),
        )
        // Corners remain proportional resize handles
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_TR,
            LassoTransformMath.hitTestSelectionBounds(boxR, boxT, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = true, allowEdgeStretch = true),
        )
        // Finger touch NEVER triggers edge stretch (inside/edge moves; outer edge halo is blocked)
        assertEquals(
            LassoTransformMath.SelectionHitZone.MOVE,
            LassoTransformMath.hitTestSelectionBounds(boxR, 650f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = false, allowEdgeStretch = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.BLOCKED_HANDLE,
            LassoTransformMath.hitTestSelectionBounds(boxR + 36f, 650f, boxL, boxT, boxR, boxB, rotX, rotY, r, allowResizeAndRotate = false, allowEdgeStretch = true),
        )
        // Thin horizontal shape suppresses Left/Right edge handles while keeping Top/Bottom active
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_TOP,
            LassoTransformMath.hitTestSelectionBounds(500f, 500f, 300f, 500f, 700f, 550f, 500f, 436f, r, allowResizeAndRotate = true, allowEdgeStretch = true),
        )
        assertEquals(
            LassoTransformMath.SelectionHitZone.RESIZE_TL,
            LassoTransformMath.hitTestSelectionBounds(300f, 520f, 300f, 500f, 700f, 550f, 500f, 436f, r, allowResizeAndRotate = true, allowEdgeStretch = true),
        )
    }

    @Test
    fun computeEdgeStretchScaleTransformsWidthAndHeightIndependently() {
        // Stretch right edge from 200px wide to 500px wide -> scaleX = 2.5, scaleY = 1.0
        val (rx, ry) = LassoTransformMath.computeEdgeStretchScale(
            zone = LassoTransformMath.SelectionHitZone.RESIZE_RIGHT,
            pointerPageX = 600f,
            pointerPageY = 500f,
            origLeft = 100f,
            origTop = 200f,
            origRight = 300f,
            origBottom = 400f,
        )
        assertEquals(2.5f, rx, 0.001f)
        assertEquals(1.0f, ry, 0.001f)

        // Pull left edge inward from 200px wide to 100px wide -> scaleX = 0.5, scaleY = 1.0
        val (lx, ly) = LassoTransformMath.computeEdgeStretchScale(
            zone = LassoTransformMath.SelectionHitZone.RESIZE_LEFT,
            pointerPageX = 200f,
            pointerPageY = 300f,
            origLeft = 100f,
            origTop = 200f,
            origRight = 300f,
            origBottom = 400f,
        )
        assertEquals(0.5f, lx, 0.001f)
        assertEquals(1.0f, ly, 0.001f)

        // Pull bottom edge down from 200px tall to 350px tall -> scaleX = 1.0, scaleY = 1.75
        val (bx, by) = LassoTransformMath.computeEdgeStretchScale(
            zone = LassoTransformMath.SelectionHitZone.RESIZE_BOTTOM,
            pointerPageX = 250f,
            pointerPageY = 550f,
            origLeft = 100f,
            origTop = 200f,
            origRight = 300f,
            origBottom = 400f,
        )
        assertEquals(1.0f, bx, 0.001f)
        assertEquals(1.75f, by, 0.001f)

        // Drag top edge past bottom edge -> clamps safely to minSpan/minScale without inverting
        val (tx, ty) = LassoTransformMath.computeEdgeStretchScale(
            zone = LassoTransformMath.SelectionHitZone.RESIZE_TOP,
            pointerPageX = 200f,
            pointerPageY = 600f,
            origLeft = 100f,
            origTop = 200f,
            origRight = 300f,
            origBottom = 400f,
        )
        assertEquals(1.0f, tx, 0.001f)
        assertEquals(0.14f, ty, 0.001f)
    }

    @Test
    fun outsideTapExitGateDefersExitUntilStylusLiftsWithoutDoubleFiring() {
        val gate = LassoTransformMath.OutsideTapExitGate()
        assertFalse(gate.pending)
        assertFalse(gate.onUpOrCancel())

        // Single stylus tap outside selection: armed on DOWN, exits ONLY on UP (never twice)
        gate.armOnDown(activePointerId = 7)
        assertTrue(gate.pending)
        assertFalse(gate.onPointerUp(liftedPointerId = 3)) // unrelated palm pointer lifting does not fire
        assertTrue(gate.onUpOrCancel())
        assertFalse(gate.pending)
        assertFalse(gate.onUpOrCancel())

        // Multi-touch (palm still resting while stylus lifts first via ACTION_POINTER_UP)
        gate.armOnDown(activePointerId = 9)
        assertTrue(gate.onPointerUp(liftedPointerId = 9))
        assertFalse(gate.pending)
        // Subsequent final ACTION_UP when palm later lifts must NOT double-fire
        assertFalse(gate.onUpOrCancel())
    }
}
