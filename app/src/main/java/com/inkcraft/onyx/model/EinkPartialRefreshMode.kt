package com.inkcraft.onyx.model

import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Pure decision policy for Boox Go 10.3 (SDM680) partial SurfaceView E-Ink refreshes,
 * manual Full Refresh lifecycle, and in-canvas popover de-ghosting.
 *
 * Hardware facts verified across v0.39-v0.43 on Boox Go 10.3:
 *  1. Manual Full Refresh MUST NOT call `PEN_PAUSE(3)` / `leaveScribbleMode()`; keeping
 *     `PEN_DRAWING(2)` active across `repaintEveryThing(UpdateMode.GC)` plus an invisible
 *     sub-pixel stroke prime preserves SurfaceFlinger's handwriting session so Side Rail taps
 *     never trigger full-screen refreshes afterward.
 *  2. In-canvas popovers (Pen Settings / Eraser Settings) post ONE single final frame in
 *     `HAND_WRITING_REPAINT_MODE` (never a multi-frame BLACK/WHITE sleep scrub, which adds lag
 *     and can stall on a blank white box if EPDC drops the trailing frame), followed on open and
 *     close by a localized UI-thread `EpdController.refreshScreenRegion(..., UpdateMode.REGAL)`
 *     strictly over the card rect for fast, flashless Carta 1200 anti-ghosting.
 */
object EinkPartialRefreshMode {

    const val POPOVER_REGAL_CLEANUP_DELAY_MS = 40L

    @JvmStatic
    fun resolveUpdateMode(hardwareHandwritingPrimed: Boolean): UpdateMode {
        return UpdateMode.HAND_WRITING_REPAINT_MODE
    }

    @JvmStatic
    fun resolvePopoverDeghostMode(): UpdateMode = UpdateMode.REGAL

    @JvmStatic
    fun shouldPauseRawDrawingForFullRefresh(): Boolean = false

    @JvmStatic
    fun shouldResetImmediatelyAfterPartialPost(): Boolean = false

    @JvmStatic
    fun shouldDeghostOnPopoverTransition(isOpenOrClose: Boolean): Boolean = isOpenOrClose
}
