package com.notesalternative.app.ui

import kotlin.math.hypot

/**
 * Pure JVM-testable tap recognizer tailored for tilted Wacom/EMR styluses (e.g. LAMY AL-star EMR
 * on Onyx Boox Go 10.3) tapping edge buttons such as the Side Rail Back button.
 *
 * When a stylus is held at a 35-60 degree writing angle near the top-left glass bezel, two physical
 * effects cause standard Android `View.OnClickListener` to drop clicks:
 *  1. Slight coil-vs-tip lift-off drift as pressure drops to 0 before `ACTION_UP`.
 *  2. Edge parallax shifting `ACTION_UP` a few millimeters past the narrow button bounds.
 *
 * This guard tracks down/move/up in screen coordinates with a generous tilted-stylus lift-off
 * margin around the button bounds while still cleanly canceling genuine drags away from the button.
 */
class TiltedStylusTapGuard(
    private val stylusOutsetPx: Float,
    private val stylusMaxTravelPx: Float,
    private val fingerOutsetPx: Float,
    private val fingerMaxTravelPx: Float,
    private val maxTapDurationMs: Long = 950L,
) {
    private var armed = false
    private var isStylus = false
    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var boundsLeft = 0f
    private var boundsTop = 0f
    private var boundsRight = 0f
    private var boundsBottom = 0f

    val isArmed: Boolean get() = armed

    fun onDown(
        rawX: Float,
        rawY: Float,
        timeMs: Long,
        stylus: Boolean,
        targetLeft: Float,
        targetTop: Float,
        targetRight: Float,
        targetBottom: Float,
    ) {
        armed = true
        isStylus = stylus
        downX = rawX
        downY = rawY
        downTimeMs = timeMs
        boundsLeft = targetLeft
        boundsTop = targetTop
        boundsRight = targetRight
        boundsBottom = targetBottom
    }

    /** Returns `true` if the tap remains armed after observing a move to `(rawX, rawY)`. */
    fun onMove(rawX: Float, rawY: Float): Boolean {
        if (!armed) return false
        if (!isWithinTolerance(rawX, rawY)) {
            armed = false
        }
        return armed
    }

    /**
     * Evaluates an `ACTION_UP` event and returns `true` iff this gesture should trigger the button
     * click. Always resets internal state.
     */
    fun onUp(rawX: Float, rawY: Float, timeMs: Long): Boolean {
        val shouldFire = armed &&
            (timeMs - downTimeMs) in 0L..maxTapDurationMs &&
            isWithinTolerance(rawX, rawY)
        reset()
        return shouldFire
    }

    fun onCancel() {
        reset()
    }

    private fun reset() {
        armed = false
        isStylus = false
    }

    private fun isWithinTolerance(rawX: Float, rawY: Float): Boolean {
        val outset = if (isStylus) stylusOutsetPx else fingerOutsetPx
        val maxTravel = if (isStylus) stylusMaxTravelPx else fingerMaxTravelPx
        val insideExpandedBounds = rawX >= (boundsLeft - outset) &&
            rawX <= (boundsRight + outset) &&
            rawY >= (boundsTop - outset) &&
            rawY <= (boundsBottom + outset)
        if (!insideExpandedBounds) return false
        val travel = hypot((rawX - downX).toDouble(), (rawY - downY).toDouble()).toFloat()
        return travel <= maxTravel
    }
}
