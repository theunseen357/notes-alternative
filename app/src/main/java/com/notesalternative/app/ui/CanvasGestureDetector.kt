package com.notesalternative.app.ui

import android.view.MotionEvent
import com.notesalternative.app.model.PalmRejectionGuard
import com.notesalternative.app.model.ViewportState
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Finger-only touch gesture detector for the unified Onyx SurfaceView canvas (supports both
 * Fullscreen and Dual-Pane 50/50 Split Screen) with 5-layer automatic Palm Rejection:
 *  1. Stylus hover/touch proximity lockout (`180 ms`) blocks accidental palm pinch-zoom/pan/swipe
 *     while letting deliberate finger zoom work almost immediately after lifting the pen.
 *  2. Separate touch-only cooldown (`110 ms`) for crisp 2/3-finger double-tap Undo/Redo so you can
 *     keep your pen hovering in one hand and reliably double-tap Undo with your other hand.
 *  3. Hardware `TOOL_TYPE_PALM`, `FLAG_CANCELED`, and oversized palm-blob contact rejection.
 *  4. Strict 2-finger-only pinch/pan (rejects 3+ sliding palm contacts & stale resting-palm heels).
 *  5. Strict stationary, full-lift 2/3-finger double-tap validation (zero palm-bounce Undo triggers)
 *     plus retroactive stylus-arrival abort & rewind for accidental palm zoom.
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

    // Automatic EMR stylus-proximity palm rejection state (hover vs physical glass touch tracked separately)
    private var lastStylusEventMs = 0L
    private var lastStylusTouchMs = 0L
    private var stylusTouchingGlass = false

    // Single-finger tracking (for deliberate edge-to-edge page swipe ONLY — NEVER pans!)
    private var downX = 0f
    private var downY = 0f
    private var firstPointerDownTime = 0L

    // Strict multi-finger double-tap tracking (requires clean full lift + stationary fingers)
    private var multiTapPeakFingers = 0
    private var multiTapStartTime = 0L
    private var multiTapFirstPointerAgeMs = 0L
    private var multiTapStartFocusX = 0f
    private var multiTapStartFocusY = 0f
    private var multiTapStartSpan = 0f
    private var multiTapMaxMovePx = 0f
    private var multiTapMaxSpanDeltaPx = 0f
    private var anyPointerLiftedDuringTap = false
    private var multiTapInvalidated = false
    private var pinchCandidateAllowed = false
    private val multiTapPointerDownPos = HashMap<Int, Pair<Float, Float>>(4)

    private var lastMultiTapEndTime = 0L
    private var lastMultiTapFingers = 0
    private var lastMultiTapFocusX = 0f
    private var lastMultiTapFocusY = 0f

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
     *  - Hover & touch BOTH lock out pinch-zoom/pan/swipe and retroactively abort palm zoom.
     *  - ONLY physical glass touch clears pending 2-finger Undo taps (so hovering with your pen
     *    in one hand never interferes with deliberate 2-finger Undo tapping with your other hand!).
     */
    fun onStylusActivity(eventTimeMs: Long, touchingGlass: Boolean) {
        if (eventTimeMs > lastStylusEventMs) {
            lastStylusEventMs = eventTimeMs
        }
        if (touchingGlass && eventTimeMs > lastStylusTouchMs) {
            lastStylusTouchMs = eventTimeMs
        }
        stylusTouchingGlass = touchingGlass

        if (mode == Mode.PINCH_PAN &&
            PalmRejectionGuard.shouldAbortActiveGestureOnStylusArrival(eventTimeMs, gestureStartTimeMs)
        ) {
            val baseVp = gestureBaseViewport
            mode = Mode.PALM_REJECTED
            resetTapTracking()
            callbacks.onViewportGestureCancelled(baseVp)
            return
        }

        if (touchingGlass) {
            // Pen physically touched glass -> clear pending half-taps and reject concurrent touches
            lastMultiTapFingers = 0
            lastMultiTapEndTime = 0L
            if (mode == Mode.SINGLE_FINGER_TRACKING || mode == Mode.MULTI_TAP_CANDIDATE) {
                mode = Mode.PALM_REJECTED
                resetTapTracking()
            }
        } else {
            // Pen is hovering in air -> prevent pinch-pan from starting, while still allowing crisp 2-finger tap Undo!
            pinchCandidateAllowed = false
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

        // Layer 1 & 2: Reject palm-sized contacts or touches while pen is physically pressing/just lifted
        val palmDetected = containsPalmContact(event)
        val viewportBlockedByStylus = PalmRejectionGuard.isBlockedByStylusActivity(
            nowMs = now,
            stylusTouching = stylusTouchingGlass,
            lastStylusEventMs = lastStylusEventMs,
        )
        val tapBlockedByStylusTouch = PalmRejectionGuard.isTapBlockedByStylusTouch(
            nowMs = now,
            stylusTouching = stylusTouchingGlass,
            lastStylusTouchMs = lastStylusTouchMs,
        )

        if (action == MotionEvent.ACTION_DOWN) {
            firstPointerDownTime = now
            pinchCandidateAllowed = false
            if (palmDetected || tapBlockedByStylusTouch) {
                mode = Mode.PALM_REJECTED
                resetTapTracking()
                lastMultiTapFingers = 0
                lastMultiTapEndTime = 0L
                return true
            }
        } else if (mode == Mode.PALM_REJECTED) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mode = Mode.IDLE
                resetTapTracking()
            }
            return true
        } else if (palmDetected || (tapBlockedByStylusTouch && mode != Mode.PINCH_PAN)) {
            lastMultiTapFingers = 0
            lastMultiTapEndTime = 0L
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
                multiTapPointerDownPos.clear()
                multiTapPointerDownPos[event.getPointerId(0)] = event.x to event.y
                multiTapPeakFingers = 1
                multiTapStartTime = now
                multiTapFirstPointerAgeMs = 0L
                multiTapMaxMovePx = 0f
                multiTapMaxSpanDeltaPx = 0f
                anyPointerLiftedDuringTap = false
                multiTapInvalidated = false
                mode = Mode.SINGLE_FINGER_TRACKING
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val actionIdx = event.actionIndex
                if (actionIdx in 0 until event.pointerCount) {
                    multiTapPointerDownPos[event.getPointerId(actionIdx)] =
                        event.getX(actionIdx) to event.getY(actionIdx)
                }
                val count = event.pointerCount
                if (mode == Mode.PINCH_PAN) {
                    if (count == 2) {
                        val (fx, fy, span) = computeFocusAndSpan(event)
                        lastFocusX = fx
                        lastFocusY = fy
                        val safeSpan = span.coerceAtLeast(10f)
                        lastSpan = safeSpan
                        pinchLockBaseSpan = safeSpan
                    }
                } else if (count >= 2) {
                    // Any pointer returning after a pointer already lifted within the same contact is a palm bounce!
                    if (anyPointerLiftedDuringTap || count > 3) {
                        multiTapInvalidated = true
                        lastMultiTapFingers = 0
                        lastMultiTapEndTime = 0L
                    }
                    multiTapPeakFingers = maxOf(multiTapPeakFingers, count)
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    val firstPointerAge = (now - firstPointerDownTime).coerceAtLeast(0L)
                    if (mode == Mode.SINGLE_FINGER_TRACKING) {
                        multiTapFirstPointerAgeMs = firstPointerAge
                        multiTapStartFocusX = fx
                        multiTapStartFocusY = fy
                        multiTapStartSpan = span
                        multiTapMaxMovePx = 0f
                        multiTapMaxSpanDeltaPx = 0f
                    } else {
                        multiTapFirstPointerAgeMs = maxOf(multiTapFirstPointerAgeMs, firstPointerAge)
                        multiTapStartFocusX = fx
                        multiTapStartFocusY = fy
                        multiTapStartSpan = span
                        multiTapMaxSpanDeltaPx = 0f
                    }
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = span.coerceAtLeast(10f)
                    // Pinch-pan is strictly blocked while pen hovers or within 650 ms of pen activity!
                    pinchCandidateAllowed = !viewportBlockedByStylus &&
                        PalmRejectionGuard.isValidTwoFingerPinchCandidate(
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
                        val d = hypot(event.x - downX, event.y - downY)
                        if (d > PalmRejectionGuard.TAP_MAX_MOVE_PX) {
                            multiTapInvalidated = true
                        }
                    }

                    Mode.MULTI_TAP_CANDIDATE -> {
                        // Track true per-pointer fingertip travel so lifting 1 of 3 fingers early
                        // never creates a bogus centroid/span jump that invalidates 3-finger Redo!
                        var maxPointerDrift = 0f
                        for (i in 0 until event.pointerCount) {
                            val downPos = multiTapPointerDownPos[event.getPointerId(i)] ?: continue
                            val d = hypot(event.getX(i) - downPos.first, event.getY(i) - downPos.second)
                            if (d > maxPointerDrift) maxPointerDrift = d
                        }
                        if (maxPointerDrift > multiTapMaxMovePx) multiTapMaxMovePx = maxPointerDrift
                        if (maxPointerDrift > PalmRejectionGuard.TAP_MAX_MOVE_PX) {
                            multiTapInvalidated = true
                        }
                        if (!anyPointerLiftedDuringTap &&
                            event.pointerCount >= 2 &&
                            event.pointerCount == multiTapPeakFingers
                        ) {
                            val (fx, fy, span) = computeFocusAndSpan(event)
                            val moved = hypot(fx - multiTapStartFocusX, fy - multiTapStartFocusY)
                            val spanDelta = abs(span - multiTapStartSpan)
                            if (spanDelta > multiTapMaxSpanDeltaPx) multiTapMaxSpanDeltaPx = spanDelta
                            if (spanDelta > PalmRejectionGuard.TAP_MAX_SPAN_DELTA_PX) {
                                multiTapInvalidated = true
                            }
                            if (event.pointerCount == 2 && pinchCandidateAllowed && !viewportBlockedByStylus) {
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
                                    pinchZoomUnlocked = spanDelta > PINCH_SLOP_PX
                                    lastMultiTapFingers = 0
                                    lastMultiTapEndTime = 0L
                                }
                            }
                        }
                    }

                    Mode.PINCH_PAN -> {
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

                            val updatedVp = activeViewport.zoomAndPan(
                                scaleFactor = scaleFactor,
                                focusX = fx,
                                focusY = fy - paneTopY,
                                panDx = panDx,
                                panDy = panDy,
                                viewW = viewW,
                                viewH = viewH,
                                contentH = contentH,
                            )
                            activeViewport = if (scaleFactor < 0.998f && updatedVp.scale <= ViewportState.LIVE_ZOOM_DETENT_MAX) {
                                updatedVp.snapToRestDetent(
                                    viewW = viewW,
                                    viewH = viewH,
                                    contentH = contentH,
                                    threshold = ViewportState.LIVE_ZOOM_DETENT_MAX,
                                )
                            } else {
                                updatedVp
                            }
                            callbacks.onViewportGestureUpdate(activeViewport)
                        }
                    }

                    Mode.IDLE, Mode.PALM_REJECTED -> Unit
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == Mode.MULTI_TAP_CANDIDATE) {
                    anyPointerLiftedDuringTap = true
                }
            }

            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.SINGLE_FINGER_TRACKING -> {
                        if (!viewportBlockedByStylus) {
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
                    }

                    Mode.MULTI_TAP_CANDIDATE -> {
                        val tapDuration = now - multiTapStartTime
                        val isCleanTap = PalmRejectionGuard.isValidMultiFingerTap(
                            fingerCount = multiTapPeakFingers,
                            tapDurationMs = tapDuration,
                            firstPointerAgeAtMultiMs = multiTapFirstPointerAgeMs,
                            maxMovePx = multiTapMaxMovePx,
                            spanPx = multiTapStartSpan,
                            invalidated = multiTapInvalidated,
                            maxSpanDeltaPx = multiTapMaxSpanDeltaPx,
                        )
                        if (isCleanTap) {
                            val gapSincePrevTap = multiTapStartTime - lastMultiTapEndTime
                            val driftFromPrevTap = hypot(
                                multiTapStartFocusX - lastMultiTapFocusX,
                                multiTapStartFocusY - lastMultiTapFocusY,
                            )
                            if (PalmRejectionGuard.isValidDoubleTapPair(
                                    prevFingerCount = lastMultiTapFingers,
                                    curFingerCount = multiTapPeakFingers,
                                    gapBetweenTapsMs = gapSincePrevTap,
                                    focusDriftPx = driftFromPrevTap,
                                )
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
                                lastMultiTapFocusX = multiTapStartFocusX
                                lastMultiTapFocusY = multiTapStartFocusY
                            }
                        } else {
                            lastMultiTapFingers = 0
                            lastMultiTapEndTime = 0L
                        }
                    }

                    Mode.PINCH_PAN -> {
                        val (viewW, viewH, _) = callbacks.getPaneBounds(gestureAnchorY)
                        val contentH = callbacks.getContentHeight(gestureAnchorY).coerceAtLeast(viewH)
                        val finalVp = activeViewport.snapToRestDetent(
                            viewW = viewW,
                            viewH = viewH,
                            contentH = contentH,
                            threshold = ViewportState.REST_ZOOM_DETENT_MAX,
                        )
                        activeViewport = finalVp
                        callbacks.onViewportGestureEnd(finalVp)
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
                lastMultiTapFingers = 0
                lastMultiTapEndTime = 0L
            }
        }
        return true
    }

    private fun resetTapTracking() {
        multiTapPeakFingers = 0
        multiTapFirstPointerAgeMs = 0L
        multiTapMaxMovePx = 0f
        multiTapMaxSpanDeltaPx = 0f
        anyPointerLiftedDuringTap = false
        multiTapInvalidated = false
        pinchCandidateAllowed = false
        multiTapPointerDownPos.clear()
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
        private const val SWIPE_WIDTH_FRACTION = 0.45f
        private const val SWIPE_HORIZONTAL_RATIO = 2.1f
        private const val SINGLE_TAP_SLOP_PX = 32f
        private const val SINGLE_TAP_MAX_DURATION_MS = 360L
    }
}
