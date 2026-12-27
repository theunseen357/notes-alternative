package com.inkcraft.onyx.ui

import android.view.MotionEvent
import com.inkcraft.onyx.model.PalmRejectionGuard
import com.inkcraft.onyx.model.ViewportState
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Finger-only touch gesture detector for the unified Onyx SurfaceView canvas (supports both
 * Fullscreen and Dual-Pane 50/50 Split Screen) with built-in 5-layer automatic Palm Rejection:
 *  1. Stylus hover/writing proximity lockout (650 ms cooldown after EMR pen activity).
 *  2. Hardware `TOOL_TYPE_PALM`, `FLAG_CANCELED`, and oversized palm-blob contact rejection.
 *  3. Strict 2-finger-only pinch/pan (rejects 3+ sliding palm contacts & stale resting-palm heels).
 *  4. 300-PPI calibrated intentional pinch-zoom slop so palm-flesh shifts never trigger zoom.
 *  5. Retroactive stylus-arrival abort & rewind if a palm started zooming moments before pen hover.
 *
 * Deliberate gestures when pen is lifted away:
 *  - 2-finger double-tap -> Undo on tapped pane (Top or Bottom).
 *  - 3-finger double-tap -> Redo on tapped pane (Top or Bottom).
 *  - 2-finger pan & pinch-to-zoom independently on Top or Bottom half.
 *  - Deliberate single-finger horizontal sweep across >= 45% of width (at 1x) -> page turn.
 */
class CanvasGestureDetector(
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun getViewport(anchorY: Float): ViewportState
        /** Returns Triple(paneWidth, paneHeight, paneTopY) for the pane containing [anchorY]. */
        fun getPaneBounds(anchorY: Float): Triple<Float, Float, Float>
        fun getContentHeight(anchorY: Float): Float
        fun onTwoFingerDoubleTap(anchorY: Float)
        fun onThreeFingerDoubleTap(anchorY: Float)
        fun onViewportGestureStart(anchorY: Float, baseViewport: ViewportState)
        fun onViewportGestureUpdate(newViewport: ViewportState)
        fun onViewportGestureEnd(finalViewport: ViewportState)
        fun onViewportGestureCancelled(baseViewport: ViewportState) {
            onViewportGestureEnd(baseViewport)
        }
        fun onSwipeNextPage(anchorY: Float)
        fun onSwipePrevPage(anchorY: Float)
        fun onSingleFingerTap(x: Float, y: Float) {}
    }

    private enum class Mode {
        IDLE,
        SINGLE_FINGER_TRACKING,
        MULTI_TAP_CANDIDATE,
        PINCH_PAN,
        PALM_REJECTED,
    }

    private var mode = Mode.IDLE

    // Automatic EMR stylus-proximity palm rejection state
    private var lastStylusEventMs = 0L
    private var stylusTouchingGlass = false

    // Single-finger tracking (for deliberate edge-to-edge page swipe ONLY — NEVER pans!)
    private var downX = 0f
    private var downY = 0f
    private var firstPointerDownTime = 0L

    // Multi-finger tap / double-tap tracking
    private var multiTapPeakFingers = 0
    private var multiTapStartTime = 0L
    private var multiTapStartFocusX = 0f
    private var multiTapStartFocusY = 0f
    private var multiTapStartSpan = 0f
    private var droppedToSingleFingerDuringTwoTap = false
    private var bouncedTwoFingerDoubleTap = false
    private var pinchCandidateAllowed = false

    private var lastMultiTapEndTime = 0L
    private var lastMultiTapFingers = 0

    // 2-finger pinch/pan tracking (locked to the pane where the 2-finger gesture began)
    private var gestureAnchorY = 0f
    private var gestureStartTimeMs = 0L
    private var gestureBaseViewport = ViewportState.IDENTITY
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var lastSpan = 0f
    private var pinchLockBaseSpan = 0f
    private var pinchZoomUnlocked = false
    private var activeViewport = ViewportState.IDENTITY

    /**
     * Notifies the gesture detector of EMR stylus hover or contact activity.
     * Blocks capacitive palm touches during & shortly after writing, and retroactively cancels
     * an accidental palm-started zoom if the stylus enters hover/touch right after the palm landed.
     */
    fun onStylusActivity(eventTimeMs: Long, touchingGlass: Boolean) {
        if (eventTimeMs > lastStylusEventMs) {
            lastStylusEventMs = eventTimeMs
        }
        stylusTouchingGlass = touchingGlass
        if (mode == Mode.PINCH_PAN &&
            PalmRejectionGuard.shouldAbortActiveGestureOnStylusArrival(eventTimeMs, gestureStartTimeMs)
        ) {
            val baseVp = gestureBaseViewport
            mode = Mode.PALM_REJECTED
            resetTapTracking()
            callbacks.onViewportGestureCancelled(baseVp)
        } else if (mode == Mode.SINGLE_FINGER_TRACKING || mode == Mode.MULTI_TAP_CANDIDATE) {
            mode = Mode.PALM_REJECTED
            resetTapTracking()
        }
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        val now = event.eventTime
        // Ignore stylus / eraser completely — Onyx hardware owns them (and refresh stylus guard)
        for (i in 0 until event.pointerCount) {
            val tool = event.getToolType(i)
            if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) {
                val down = event.actionMasked != MotionEvent.ACTION_UP &&
                    event.actionMasked != MotionEvent.ACTION_CANCEL
                onStylusActivity(now, touchingGlass = down)
                return true
            }
        }

        val action = event.actionMasked

        // Layer 1 & 2: Reject capacitive touch when EMR stylus is active/hovering or palm contact detected
        val palmDetected = containsPalmContact(event)
        val stylusBlocked = PalmRejectionGuard.isBlockedByStylusActivity(now, stylusTouchingGlass, lastStylusEventMs)

        if (action == MotionEvent.ACTION_DOWN) {
            firstPointerDownTime = now
            pinchCandidateAllowed = false
            if (palmDetected || stylusBlocked) {
                mode = Mode.PALM_REJECTED
                resetTapTracking()
                return true
            }
        } else if (mode == Mode.PALM_REJECTED) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mode = Mode.IDLE
                resetTapTracking()
            }
            return true
        } else if (palmDetected || (stylusBlocked && mode != Mode.PINCH_PAN)) {
            if (mode == Mode.PINCH_PAN) {
                val baseVp = gestureBaseViewport
                mode = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    Mode.IDLE
                } else {
                    Mode.PALM_REJECTED
                }
                resetTapTracking()
                callbacks.onViewportGestureCancelled(baseVp)
            } else {
                mode = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    Mode.IDLE
                } else {
                    Mode.PALM_REJECTED
                }
                resetTapTracking()
            }
            return true
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                multiTapPeakFingers = 1
                multiTapStartTime = now
                droppedToSingleFingerDuringTwoTap = false
                bouncedTwoFingerDoubleTap = false
                mode = Mode.SINGLE_FINGER_TRACKING
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val count = event.pointerCount
                if (mode == Mode.MULTI_TAP_CANDIDATE &&
                    count == 2 &&
                    multiTapPeakFingers == 2 &&
                    droppedToSingleFingerDuringTwoTap &&
                    (now - multiTapStartTime) <= DOUBLE_TAP_GAP_MS
                ) {
                    bouncedTwoFingerDoubleTap = true
                    droppedToSingleFingerDuringTwoTap = false
                } else if (mode == Mode.PINCH_PAN) {
                    if (count == 2) {
                        // Re-anchor smoothly if a 2nd finger returned mid-gesture so there is zero jump
                        val (fx, fy, span) = computeFocusAndSpan(event)
                        lastFocusX = fx
                        lastFocusY = fy
                        val safeSpan = span.coerceAtLeast(10f)
                        lastSpan = safeSpan
                        pinchLockBaseSpan = safeSpan
                    }
                    // If count >= 3 mid-PINCH_PAN (palm landed), freeze updates cleanly without zooming
                } else if (count >= 2) {
                    multiTapPeakFingers = maxOf(multiTapPeakFingers, count)
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    multiTapStartFocusX = fx
                    multiTapStartFocusY = fy
                    multiTapStartSpan = span
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = span.coerceAtLeast(10f)
                    val firstPointerAge = (now - firstPointerDownTime).coerceAtLeast(0L)
                    // Layer 3: Only allow pinch/pan if strictly 2 fingers landed synchronously within valid span
                    pinchCandidateAllowed = PalmRejectionGuard.isValidTwoFingerPinchCandidate(
                        pointerCount = count,
                        firstPointerAgeMs = firstPointerAge,
                        initialSpanPx = span,
                    )
                    mode = Mode.MULTI_TAP_CANDIDATE
                }
            }

            MotionEvent.ACTION_MOVE -> {
                when (mode) {
                    Mode.SINGLE_FINGER_TRACKING -> {
                        // Intentionally NEVER pan with 1 finger — panning & zooming are strictly 2-finger gestures
                    }

                    Mode.MULTI_TAP_CANDIDATE -> {
                        if (event.pointerCount == 2 && pinchCandidateAllowed && !bouncedTwoFingerDoubleTap) {
                            val (fx, fy, span) = computeFocusAndSpan(event)
                            val moved = hypot(fx - multiTapStartFocusX, fy - multiTapStartFocusY)
                            val spanDelta = abs(span - multiTapStartSpan)
                            if (moved > MULTI_TAP_SLOP_PX || spanDelta > PINCH_SLOP_PX) {
                                mode = Mode.PINCH_PAN
                                gestureAnchorY = multiTapStartFocusY
                                gestureStartTimeMs = now
                                activeViewport = callbacks.getViewport(gestureAnchorY)
                                gestureBaseViewport = activeViewport
                                callbacks.onViewportGestureStart(gestureAnchorY, activeViewport)
                                lastFocusX = fx
                                lastFocusY = fy
                                val safeSpan = span.coerceAtLeast(10f)
                                lastSpan = safeSpan
                                pinchLockBaseSpan = safeSpan
                                // Unlock zoom only when the user intentionally spread/pinched >= PINCH_SLOP_PX
                                pinchZoomUnlocked = spanDelta > PINCH_SLOP_PX
                            }
                        }
                    }

                    Mode.PINCH_PAN -> {
                        // Strictly require EXACTLY 2 fingers to move or zoom (3+ contacts = resting palm!)
                        if (event.pointerCount == 2) {
                            val (viewW, viewH, paneTopY) = callbacks.getPaneBounds(gestureAnchorY)
                            val contentH = callbacks.getContentHeight(gestureAnchorY).coerceAtLeast(viewH)
                            val (fx, fy, span) = computeFocusAndSpan(event)
                            val safePrevSpan = lastSpan.coerceAtLeast(10f)
                            val safeSpan = span.coerceAtLeast(10f)
                            val scaleFactor = if (!pinchZoomUnlocked) {
                                if (abs(safeSpan - pinchLockBaseSpan) >= PINCH_UNLOCK_SLOP_PX) {
                                    pinchZoomUnlocked = true
                                    1f
                                } else {
                                    1f
                                }
                            } else {
                                (safeSpan / safePrevSpan).coerceIn(0.75f, 1.35f)
                            }
                            val panDx = fx - lastFocusX
                            val panDy = fy - lastFocusY
                            lastFocusX = fx
                            lastFocusY = fy
                            lastSpan = safeSpan

                            activeViewport = activeViewport.zoomAndPan(
                                scaleFactor = scaleFactor,
                                focusX = fx,
                                focusY = fy - paneTopY,
                                panDx = panDx,
                                panDy = panDy,
                                viewW = viewW,
                                viewH = viewH,
                                contentH = contentH,
                            )
                            callbacks.onViewportGestureUpdate(activeViewport)
                        }
                    }

                    Mode.IDLE, Mode.PALM_REJECTED -> Unit
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == Mode.MULTI_TAP_CANDIDATE &&
                    multiTapPeakFingers == 2 &&
                    event.pointerCount == 2
                ) {
                    droppedToSingleFingerDuringTwoTap = true
                }
            }

            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.SINGLE_FINGER_TRACKING -> {
                        val dx = event.x - downX
                        val dy = event.y - downY
                        val absDx = abs(dx)
                        val absDy = abs(dy)
                        val tapDist = hypot(dx, dy)
                        if (tapDist <= SINGLE_TAP_SLOP_PX && (now - multiTapStartTime) <= SINGLE_TAP_MAX_DURATION_MS) {
                            callbacks.onSingleFingerTap(event.x, event.y)
                        } else {
                            val (viewW, _, _) = callbacks.getPaneBounds(downY)
                            val vp = callbacks.getViewport(downY)
                            if (!vp.isScaled && viewW > 0f) {
                                // Deliberate nearly edge-to-edge horizontal swipe (>= 45% screen width)
                                if (absDx >= viewW * SWIPE_WIDTH_FRACTION && absDx > absDy * SWIPE_HORIZONTAL_RATIO) {
                                    if (dx < 0f) {
                                        callbacks.onSwipeNextPage(downY)
                                    } else {
                                        callbacks.onSwipePrevPage(downY)
                                    }
                                }
                            }
                        }
                    }

                    Mode.MULTI_TAP_CANDIDATE -> {
                        if (bouncedTwoFingerDoubleTap) {
                            lastMultiTapFingers = 0
                            lastMultiTapEndTime = 0L
                            callbacks.onTwoFingerDoubleTap(multiTapStartFocusY)
                        } else {
                            val tapDuration = now - multiTapStartTime
                            if (tapDuration <= MULTI_TAP_MAX_DURATION_MS && multiTapPeakFingers in 2..3) {
                                val gapSincePrevTap = multiTapStartTime - lastMultiTapEndTime
                                if (lastMultiTapFingers == multiTapPeakFingers &&
                                    gapSincePrevTap in 0L..DOUBLE_TAP_GAP_MS
                                ) {
                                    val fingers = multiTapPeakFingers
                                    lastMultiTapFingers = 0
                                    lastMultiTapEndTime = 0L
                                    if (fingers == 2) {
                                        callbacks.onTwoFingerDoubleTap(multiTapStartFocusY)
                                    } else if (fingers == 3) {
                                        callbacks.onThreeFingerDoubleTap(multiTapStartFocusY)
                                    }
                                } else {
                                    lastMultiTapFingers = multiTapPeakFingers
                                    lastMultiTapEndTime = now
                                }
                            }
                        }
                    }

                    Mode.PINCH_PAN -> {
                        callbacks.onViewportGestureEnd(activeViewport)
                    }

                    Mode.IDLE, Mode.PALM_REJECTED -> Unit
                }
                mode = Mode.IDLE
                resetTapTracking()
            }

            MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.PINCH_PAN) {
                    callbacks.onViewportGestureCancelled(gestureBaseViewport)
                }
                mode = Mode.IDLE
                resetTapTracking()
            }
        }
        return true
    }

    private fun resetTapTracking() {
        multiTapPeakFingers = 0
        droppedToSingleFingerDuringTwoTap = false
        bouncedTwoFingerDoubleTap = false
        pinchCandidateAllowed = false
        gestureStartTimeMs = 0L
    }

    private fun containsPalmContact(event: MotionEvent): Boolean {
        val flags = event.flags
        for (i in 0 until event.pointerCount) {
            if (PalmRejectionGuard.isPalmPointer(
                    toolType = event.getToolType(i),
                    eventFlags = flags,
                    touchMajorPx = event.getTouchMajor(i),
                    normalizedSize = event.getSize(i),
                )
            ) {
                return true
            }
        }
        return false
    }

    private fun computeFocusAndSpan(event: MotionEvent): Triple<Float, Float, Float> {
        val count = event.pointerCount.coerceAtLeast(1)
        var sumX = 0f
        var sumY = 0f
        for (i in 0 until count) {
            sumX += event.getX(i)
            sumY += event.getY(i)
        }
        val fx = sumX / count
        val fy = sumY / count
        var sumDist = 0f
        for (i in 0 until count) {
            sumDist += hypot(event.getX(i) - fx, event.getY(i) - fy)
        }
        val span = (sumDist / count) * 2f
        return Triple(fx, fy, span)
    }

    companion object {
        // Calibrated for 300 PPI Carta 1200 (Boox Go 10.3): resists palm-flesh squishing/drift
        private const val MULTI_TAP_SLOP_PX = 76f
        private const val PINCH_SLOP_PX = 88f
        private const val PINCH_UNLOCK_SLOP_PX = 72f
        private const val MULTI_TAP_MAX_DURATION_MS = 420L
        private const val DOUBLE_TAP_GAP_MS = 560L
        private const val SWIPE_WIDTH_FRACTION = 0.45f
        private const val SWIPE_HORIZONTAL_RATIO = 2.1f
        private const val SINGLE_TAP_SLOP_PX = 32f
        private const val SINGLE_TAP_MAX_DURATION_MS = 360L
    }
}
