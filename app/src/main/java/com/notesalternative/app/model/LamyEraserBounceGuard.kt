package com.notesalternative.app.model

/**
 * Pure state machine guarding against partial/flickering LAMY EMR side-button eraser presses:
 *  - Routes raw draw callbacks directly into erasing whenever the side button is pressed.
 *  - Suppresses stray accidental ink dots/scribbles if the user's thumb slips briefly off the
 *    eraser button right after a shortcut erase (< 200 ms).
 *  - Discards tiny pre-button ink stubs (< 280 ms or <= 90 px) if the user touched the screen
 *    just before finishing pressing the side eraser button.
 */
class LamyEraserBounceGuard(
    private val postEraseBounceGuardMs: Long = 200L,
    private val preButtonStubMaxDurationMs: Long = 280L,
    private val preButtonStubMaxSpanPx: Float = 90f,
) {
    enum class RawDrawStartAction {
        ALLOW_DRAW,
        ROUTE_TO_ERASE,
        SUPPRESS_BOUNCE,
    }

    @Volatile
    private var sideButtonPressed: Boolean = false

    @Volatile
    private var lastSideButtonPressedMs: Long = -10_000L

    @Volatile
    private var lastShortcutEraseEndMs: Long = -10_000L

    @Volatile
    private var activeDrawStartMs: Long = -10_000L

    @Volatile
    private var sideButtonPressedDuringDraw: Boolean = false

    fun onSideButtonObserved(pressed: Boolean, nowMs: Long) {
        sideButtonPressed = pressed
        if (pressed) {
            lastSideButtonPressedMs = nowMs
            if (activeDrawStartMs > 0L) {
                sideButtonPressedDuringDraw = true
            }
        }
    }

    fun onShortcutEraseEnded(nowMs: Long) {
        lastShortcutEraseEndMs = nowMs
        activeDrawStartMs = -10_000L
        sideButtonPressedDuringDraw = false
    }

    fun classifyRawDrawStart(nowMs: Long): RawDrawStartAction {
        if (sideButtonPressed) {
            return RawDrawStartAction.ROUTE_TO_ERASE
        }
        val sinceEraseEnd = nowMs - lastShortcutEraseEndMs
        if (lastShortcutEraseEndMs > 0L && sinceEraseEnd in 0L..postEraseBounceGuardMs) {
            return RawDrawStartAction.SUPPRESS_BOUNCE
        }
        return RawDrawStartAction.ALLOW_DRAW
    }

    fun onDrawStarted(nowMs: Long) {
        activeDrawStartMs = nowMs
        sideButtonPressedDuringDraw = sideButtonPressed
    }

    fun shouldDiscardDrawOnCommit(nowMs: Long, maxSpanPx: Float): Boolean {
        val triggeredByButton = sideButtonPressedDuringDraw || sideButtonPressed
        val durationMs = if (activeDrawStartMs > 0L) (nowMs - activeDrawStartMs) else Long.MAX_VALUE
        activeDrawStartMs = -10_000L
        sideButtonPressedDuringDraw = false
        if (!triggeredByButton) {
            return false
        }
        return durationMs <= preButtonStubMaxDurationMs || maxSpanPx <= preButtonStubMaxSpanPx
    }

    fun reset() {
        sideButtonPressed = false
        lastSideButtonPressedMs = -10_000L
        lastShortcutEraseEndMs = -10_000L
        activeDrawStartMs = -10_000L
        sideButtonPressedDuringDraw = false
    }
}
