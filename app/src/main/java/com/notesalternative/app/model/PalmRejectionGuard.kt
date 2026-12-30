package com.notesalternative.app.model

/**
 * Pure JVM-testable 5-layer automatic Palm Rejection policy protecting E-Ink note-taking canvases
 * (e.g. Boox Go 10.3 300 PPI EMR + capacitive glass) against accidental palm-triggered pinch-zoom,
 * panning, page swipes, and palm-bounce Undo while keeping deliberate 2-finger Undo/Redo effortless
 * even when the user's pen hand hovers above the screen.
 */
object PalmRejectionGuard {

    /** Android API 31+ `MotionEvent.TOOL_TYPE_PALM` value. */
    const val TOOL_TYPE_PALM = 5

    /** Android `MotionEvent.FLAG_CANCELED` bit. */
    const val MOTION_FLAG_CANCELED = 0x20

    /** Suppress pinch-zoom/pan/swipe for 180 ms after any EMR stylus hover or touch event. */
    const val STYLUS_COOLDOWN_MS = 180L

    /**
     * Suppress 2/3-finger double-tap Undo/Redo ONLY while pen is touching glass or within 110 ms
     * of pen-up (NOT during hover), so you can lift your pen slightly and immediately double-tap
     * Undo with your other hand without pulling the stylus far away from the screen.
     */
    const val STYLUS_TAP_TOUCH_COOLDOWN_MS = 110L

    /** If a palm-started zoom is < 500 ms old when the EMR stylus enters hover/touch, abort & rewind it. */
    const val RETROACTIVE_ABORT_WINDOW_MS = 500L

    /** Short cooldown after stylus lift before allowing deliberate finger Lasso touches. */
    const val LASSO_FINGER_STYLUS_COOLDOWN_MS = 140L

    /** Maximum age of the last hover event before a missed ACTION_HOVER_EXIT auto-expires. */
    const val STYLUS_HOVER_STALE_MS = 260L

    /** Contact major axis >= 200 px (~17 mm on 300 PPI) indicates a resting palm rather than a fingertip. */
    const val MAX_FINGERTIP_TOUCH_MAJOR_PX = 200f

    /** Normalized Android touch size >= 0.42 indicates a palm blob rather than a normal fingertip. */
    const val MAX_FINGERTIP_SIZE = 0.42f

    /**
     * If pointer 0 sat on the glass for >= 850 ms before pointer 1 arrived, it is almost certainly
     * a resting palm heel followed by a pinky/edge touch — not an intentional 2-finger pinch.
     */
    const val MAX_FIRST_POINTER_AGE_FOR_PINCH_MS = 850L

    /** Realistic 2-finger pinch span bounds on 300 PPI (1860px wide): 8.5 mm .. 123 mm. */
    const val MIN_VALID_PINCH_SPAN_PX = 100f
    const val MAX_VALID_PINCH_SPAN_PX = 1450f

    /** Calibrated bounds for deliberate 2/3-finger double-tap Undo/Redo (responsive yet palm-safe). */
    const val TAP_MIN_DURATION_MS = 10L
    const val TAP_MAX_DURATION_MS = 320L
    const val TAP_MAX_DURATION_3F_MS = 380L
    const val TAP_MAX_SYNCHRONY_SKEW_MS = 180L
    const val TAP_MAX_SYNCHRONY_SKEW_3F_MS = 230L
    const val TAP_MAX_MOVE_PX = 72f
    const val TAP_MAX_SPAN_DELTA_PX = 96f
    const val TAP_MIN_SPAN_PX = 55f
    const val TAP_MAX_SPAN_PX = 640f
    const val TAP_MAX_SPAN_3F_PX = 760f
    const val DOUBLE_TAP_MIN_GAP_MS = 15L
    const val DOUBLE_TAP_MAX_GAP_MS = 520L
    const val DOUBLE_TAP_MAX_DRIFT_PX = 260f

    /**
     * Returns true when viewport gestures (pinch-zoom, pan, swipe) must be blocked because the
     * EMR stylus is touching glass, hovering nearby, or was active within [STYLUS_COOLDOWN_MS].
     */
    fun isBlockedByStylusActivity(
        nowMs: Long,
        stylusTouching: Boolean,
        lastStylusEventMs: Long,
    ): Boolean {
        if (stylusTouching) return true
        if (lastStylusEventMs <= 0L) return false
        val elapsed = nowMs - lastStylusEventMs
        return elapsed in 0L..STYLUS_COOLDOWN_MS
    }

    /**
     * Returns true when deliberate multi-finger Undo/Redo taps should be blocked because the pen
     * is currently pressing on glass or lifted less than [STYLUS_TAP_TOUCH_COOLDOWN_MS] ago.
     * Deliberately allows crisp 2-finger Undo while the stylus hovers in the air!
     */
    fun isTapBlockedByStylusTouch(
        nowMs: Long,
        stylusTouching: Boolean,
        lastStylusTouchMs: Long,
    ): Boolean {
        if (stylusTouching) return true
        if (lastStylusTouchMs <= 0L) return false
        val elapsed = nowMs - lastStylusTouchMs
        return elapsed in 0L..STYLUS_TAP_TOUCH_COOLDOWN_MS
    }

    /**
     * Returns true when a capacitive finger touch in Lasso mode must be suppressed because the
     * EMR stylus is currently touching glass, actively hovering nearby, or lifted within
     * [LASSO_FINGER_STYLUS_COOLDOWN_MS].
     *
     * Auto-expires stale hover state after [STYLUS_HOVER_STALE_MS] in case the driver drops an
     * `ACTION_HOVER_EXIT` event.
     */
    fun isFingerLassoBlockedByStylus(
        nowMs: Long,
        stylusTouching: Boolean,
        stylusHovering: Boolean,
        lastStylusTouchMs: Long,
        lastStylusHoverMs: Long,
    ): Boolean {
        if (stylusTouching) return true
        if (stylusHovering && lastStylusHoverMs > 0L) {
            val hoverAge = nowMs - lastStylusHoverMs
            if (hoverAge in 0L..STYLUS_HOVER_STALE_MS) return true
        }
        if (lastStylusTouchMs > 0L) {
            val touchAge = nowMs - lastStylusTouchMs
            if (touchAge in 0L..LASSO_FINGER_STYLUS_COOLDOWN_MS) return true
        }
        return false
    }

    /**
     * Returns true when a single pointer's hardware toolType, cancel flag, or contact footprint
     * matches a resting palm rather than a normal human fingertip.
     */
    fun isPalmPointer(
        toolType: Int,
        eventFlags: Int,
        touchMajorPx: Float,
        normalizedSize: Float,
    ): Boolean {
        if (toolType == TOOL_TYPE_PALM) return true
        if ((eventFlags and MOTION_FLAG_CANCELED) != 0) return true
        if (touchMajorPx.isFinite() && touchMajorPx >= MAX_FINGERTIP_TOUCH_MAJOR_PX) return true
        if (normalizedSize.isFinite() && normalizedSize >= MAX_FINGERTIP_SIZE) return true
        return false
    }

    /**
     * Returns true when a 2-finger gesture qualifies as a genuine deliberate pinch/pan rather than
     * a resting palm heel followed later by an accidental second contact or 3+ palm blobs.
     */
    fun isValidTwoFingerPinchCandidate(
        pointerCount: Int,
        firstPointerAgeMs: Long,
        initialSpanPx: Float,
    ): Boolean {
        if (pointerCount != 2) return false
        if (firstPointerAgeMs > MAX_FIRST_POINTER_AGE_FOR_PINCH_MS) return false
        if (!initialSpanPx.isFinite()) return false
        return initialSpanPx in MIN_VALID_PINCH_SPAN_PX..MAX_VALID_PINCH_SPAN_PX
    }

    /**
     * Returns true if an active pinch/pan gesture just started moments before the EMR stylus
     * entered hover/touch range and should be aborted & rewound to its pre-palm viewport.
     */
    fun shouldAbortActiveGestureOnStylusArrival(
        nowMs: Long,
        gestureStartedAtMs: Long,
    ): Boolean {
        if (gestureStartedAtMs <= 0L) return false
        val age = nowMs - gestureStartedAtMs
        return age in 0L..RETROACTIVE_ABORT_WINDOW_MS
    }

    /**
     * Returns true ONLY for a crisp, stationary, synchronous 2- or 3-finger fingertip tap —
     * rejecting resting palm heels, sliding hands, wide palm-to-wrist spans, and pointer bounces.
     */
    fun isValidMultiFingerTap(
        fingerCount: Int,
        tapDurationMs: Long,
        firstPointerAgeAtMultiMs: Long,
        maxMovePx: Float,
        spanPx: Float,
        invalidated: Boolean,
        maxSpanDeltaPx: Float = 0f,
    ): Boolean {
        if (invalidated) return false
        if (fingerCount !in 2..3) return false
        val maxDuration = if (fingerCount == 3) TAP_MAX_DURATION_3F_MS else TAP_MAX_DURATION_MS
        val maxSkew = if (fingerCount == 3) TAP_MAX_SYNCHRONY_SKEW_3F_MS else TAP_MAX_SYNCHRONY_SKEW_MS
        val maxSpan = if (fingerCount == 3) TAP_MAX_SPAN_3F_PX else TAP_MAX_SPAN_PX
        if (tapDurationMs !in TAP_MIN_DURATION_MS..maxDuration) return false
        if (firstPointerAgeAtMultiMs !in 0L..maxSkew) return false
        if (!maxMovePx.isFinite() || maxMovePx > TAP_MAX_MOVE_PX) return false
        if (!maxSpanDeltaPx.isFinite() || maxSpanDeltaPx > TAP_MAX_SPAN_DELTA_PX) return false
        if (!spanPx.isFinite() || spanPx !in TAP_MIN_SPAN_PX..maxSpan) return false
        return true
    }

    /**
     * Returns true ONLY when two clean multi-finger taps (with all fingers fully lifted between them)
     * have the same finger count, fall within [DOUBLE_TAP_MIN_GAP_MS]..[DOUBLE_TAP_MAX_GAP_MS], and
     * land within [DOUBLE_TAP_MAX_DRIFT_PX] of each other.
     */
    fun isValidDoubleTapPair(
        prevFingerCount: Int,
        curFingerCount: Int,
        gapBetweenTapsMs: Long,
        focusDriftPx: Float,
    ): Boolean {
        if (prevFingerCount !in 2..3 || prevFingerCount != curFingerCount) return false
        if (gapBetweenTapsMs !in DOUBLE_TAP_MIN_GAP_MS..DOUBLE_TAP_MAX_GAP_MS) return false
        if (!focusDriftPx.isFinite() || focusDriftPx > DOUBLE_TAP_MAX_DRIFT_PX) return false
        return true
    }
}
