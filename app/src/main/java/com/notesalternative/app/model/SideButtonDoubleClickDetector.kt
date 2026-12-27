package com.notesalternative.app.model

/**
 * User-configurable action triggered when double-clicking the passive Wacom EMR stylus
 * side button (e.g. LAMY AL-star EMR) while hovering within screen proximity.
 */
enum class SideButtonAction(val id: String, val label: String) {
    NONE("none", "Off"),
    UNDO("undo", "Undo"),
    REDO("redo", "Redo"),
    TOGGLE_LASSO("toggle_lasso", "Lasso"),
    TOGGLE_ERASER("toggle_eraser", "Eraser"),
    SWITCH_PREV_PEN("switch_prev_pen", "Last Pen"),
    FULL_REFRESH("full_refresh", "Refresh"),
    ;

    companion object {
        fun fromId(raw: String?): SideButtonAction {
            if (raw.isNullOrBlank()) return NONE
            return values().firstOrNull { it.id == raw } ?: NONE
        }
    }
}

/**
 * Pure state-machine detector for double-clicking a Wacom EMR stylus side button in hover.
 *
 * Design guarantees against false triggers during normal side-button erasing:
 *  - Only short hover clicks (press -> release within [maxClickDurationMs]) are counted.
 *  - Any contact between nib and glass ([onPenTouchingGlass]) immediately cancels pending clicks,
 *    so holding the button to erase or rapid erase taps on glass NEVER trigger a double-click.
 *  - Debounces mechanical switch bounce ([minClickDurationMs] / [minInterClickGapMs]) and enforces
 *    a post-trigger cooldown ([cooldownMs]) so a triple-click does not fire twice.
 */
class SideButtonDoubleClickDetector(
    private val minClickDurationMs: Long = 15L,
    private val maxClickDurationMs: Long = 400L,
    private val minInterClickGapMs: Long = 25L,
    private val doubleClickWindowMs: Long = 520L,
    private val cooldownMs: Long = 450L,
) {
    private var buttonPressed = false
    private var pressStartMs = 0L
    private var penTouchingGlass = false
    private var lastCompletedClickReleaseMs = 0L
    private var lastTriggeredMs = 0L

    fun onPenTouchingGlass(touching: Boolean) {
        penTouchingGlass = touching
        if (touching) {
            // Touching glass means user is writing or side-button erasing — cancel any click sequence.
            buttonPressed = false
            pressStartMs = 0L
            lastCompletedClickReleaseMs = 0L
        }
    }

    /**
     * Call when stylus leaves hover proximity completely (e.g. PEN: AWAY).
     */
    fun reset() {
        buttonPressed = false
        pressStartMs = 0L
        lastCompletedClickReleaseMs = 0L
    }

    /**
     * Feeds the current side-button pressed state observed from a stylus hover/button event.
     * Returns `true` exactly once when a valid double-click completes.
     */
    fun onButtonStateObserved(isPressed: Boolean, eventTimeMs: Long): Boolean {
        if (penTouchingGlass) {
            buttonPressed = false
            pressStartMs = 0L
            lastCompletedClickReleaseMs = 0L
            return false
        }

        if (isPressed) {
            if (!buttonPressed) {
                buttonPressed = true
                pressStartMs = eventTimeMs
            }
            return false
        }

        // Transition from pressed -> released
        if (!buttonPressed) return false
        buttonPressed = false

        val pressDuration = eventTimeMs - pressStartMs
        pressStartMs = 0L

        if (pressDuration < minClickDurationMs || pressDuration > maxClickDurationMs) {
            // Either micro-glitch bounce or a long hold -> not a quick click
            lastCompletedClickReleaseMs = 0L
            return false
        }

        if (lastTriggeredMs > 0L && eventTimeMs - lastTriggeredMs < cooldownMs) {
            lastCompletedClickReleaseMs = 0L
            return false
        }

        val prevRelease = lastCompletedClickReleaseMs
        if (prevRelease > 0L) {
            val gap = eventTimeMs - prevRelease
            if (gap in minInterClickGapMs..doubleClickWindowMs) {
                lastCompletedClickReleaseMs = 0L
                lastTriggeredMs = eventTimeMs
                return true
            }
        }

        lastCompletedClickReleaseMs = eventTimeMs
        return false
    }
}
