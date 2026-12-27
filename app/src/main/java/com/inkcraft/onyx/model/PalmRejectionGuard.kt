package com.inkcraft.onyx.model

/**
 * Pure JVM-testable 5-layer automatic Palm Rejection policy protecting E-Ink note-taking canvases
 * (e.g. Boox Go 10.3 300 PPI EMR + capacitive glass) against accidental palm-triggered pinch-zoom,
 * panning, or page swipes while keeping deliberate 2-finger zoom/pan effortless when the pen lifts.
 */
object PalmRejectionGuard {

    /** Android API 31+ `MotionEvent.TOOL_TYPE_PALM` value. */
    const val TOOL_TYPE_PALM = 5

    /** Android `MotionEvent.FLAG_CANCELED` bit. */
    const val MOTION_FLAG_CANCELED = 0x20

    /** Suppress capacitive finger gestures for 650 ms after the last EMR stylus hover/touch event. */
    const val STYLUS_COOLDOWN_MS = 650L

    /** If a palm-started zoom is < 500 ms old when the EMR stylus enters hover/touch, abort & rewind it. */
    const val RETROACTIVE_ABORT_WINDOW_MS = 500L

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

    /** Strict bounds for deliberate 2/3-finger double-tap Undo/Redo (immune to palm bounce/drift). */
    const val TAP_MIN_DURATION_MS = 15L
    const val TAP_MAX_DURATION_MS = 260L
    const val TAP_MAX_SYNCHRONY_SKEW_MS = 140L
    const val TAP_MAX_MOVE_PX = 42f
    const val TAP_MIN_SPAN_PX = 65f
    const val TAP_MAX_SPAN_PX = 560f
    const val DOUBLE_TAP_MIN_GAP_MS = 45L
    const val DOUBLE_TAP_MAX_GAP_MS = 420L
    const val DOUBLE_TAP_MAX_DRIFT_PX = 190f

    /**
     * Returns true when capacitive touch must be ignored because the EMR stylus is currently
     * touching the glass, hovering nearby, or was active within [STYLUS_COOLDOWN_MS].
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
    ): Boolean {
        if (invalidated) return false
        if (fingerCount !in 2..3) return false
        if (tapDurationMs !in TAP_MIN_DURATION_MS..TAP_MAX_DURATION_MS) return false
        if (firstPointerAgeAtMultiMs !in 0L..TAP_MAX_SYNCHRONY_SKEW_MS) return false
        if (!maxMovePx.isFinite() || maxMovePx > TAP_MAX_MOVE_PX) return false
        if (!spanPx.isFinite() || spanPx !in TAP_MIN_SPAN_PX..TAP_MAX_SPAN_PX) return false
        return true
    }

    /**
     * Returns true ONLY when two clean multi-finger taps (with all fingers fully lifted between them)
     * have the same finger count, fall within [DOUBLE_TAP_MIN_GAP_MS]..[DOUBLE_TAP_MAX_GAP_MS], and
     * land within [DOUBLE_TAP_MAX_DRIFT_PX] of each other (preventing unrelated hand moves from pairing).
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
