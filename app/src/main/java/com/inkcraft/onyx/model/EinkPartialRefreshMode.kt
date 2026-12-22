package com.inkcraft.onyx.model

import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Pure decision policy for Boox Go 10.3 (SDM680) partial SurfaceView E-Ink refreshes,
 * manual Full Refresh lifecycle, and in-canvas popover de-ghosting.
 *
 * Hardware facts verified across v0.39-v0.42 on Boox Go 10.3:
 *  1. Calling `setRawDrawingRenderEnabled(false)` (`leaveScribbleMode` + `PEN_PAUSE = 3`) tears
 *     down SurfaceFlinger's active hardware handwriting session, causing subsequent Side Rail
 *     commits to trigger full-screen refreshes until a hardware stroke occurs.
 *  2. Manual Full Refresh MUST NOT call `PEN_PAUSE(3)` / `leaveScribbleMode()`; instead it blits
 *     the freshly redrawn canvas via `HAND_WRITING_REPAINT_MODE` and invokes global
 *     `EpdController.repaintEveryThing(UpdateMode.GC)` directly, preserving the active session,
 *     and follows up with an invisible sub-pixel hardware stroke prime so SurfaceFlinger stays
 *     locked into partial-diff mode without waiting for a physical stylus stroke.
 *  3. Large in-canvas overlays (Pen Settings / Eraser Settings) need a localized micro-scrub
 *     (BLACK -> WHITE -> FINAL strictly inside the card rect) on open and close so Carta 1200
 *     leaves zero ghosting on either the white card or the notebook underneath.
 */
object EinkPartialRefreshMode {

    const val POPOVER_SCRUB_BLACK_HOLD_MS = 45L
    const val POPOVER_SCRUB_WHITE_HOLD_MS = 75L

    @JvmStatic
    fun resolveUpdateMode(hardwareHandwritingPrimed: Boolean): UpdateMode {
        return UpdateMode.HAND_WRITING_REPAINT_MODE
    }

    @JvmStatic
    fun shouldPauseRawDrawingForFullRefresh(): Boolean = false

    @JvmStatic
    fun shouldResetImmediatelyAfterPartialPost(): Boolean = false

    @JvmStatic
    fun shouldScrubOnPopoverTransition(isOpenOrClose: Boolean): Boolean = isOpenOrClose
}
