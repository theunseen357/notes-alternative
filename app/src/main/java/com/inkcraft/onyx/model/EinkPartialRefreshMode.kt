package com.inkcraft.onyx.model

import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Pure decision policy for Boox Go 10.3 (SDM680) E-Ink refresh behavior:
 *  1. Manual Full Refresh triggers ONE direct hardware GC pass (`EpdController.repaintEveryThing(UpdateMode.GC)`)
 *     matching Boox's own bottom-bar Full Refresh button — followed by an invisible sub-pixel
 *     handwriting prime once the GC waveform settles so Side Rail taps stay flashless afterward.
 *  2. Pen Settings and Eraser Settings use native non-focusable `PopupWindow`s (`setFocusable(false)`,
 *     `useGCForNewSurface(false)`, `HAND_WRITING_REPAINT_MODE`) and pause ONLY the raw input reader
 *     (`setRawInputReaderEnable(false)` without `PEN_PAUSE(3)` / `leaveScribbleMode`) — eliminating
 *     both the bottom navigation bar reveal and the full-screen flash on popup open.
 *  3. Lightweight Side Rail and Study Tape partial updates keep `HAND_WRITING_REPAINT_MODE` without
 *     calling `resetViewUpdateMode` immediately after `unlockCanvasAndPost`.
 */
object EinkPartialRefreshMode {

    const val POST_FULL_REFRESH_PRIME_DELAY_MS = 520L

    @JvmStatic
    fun resolveUpdateMode(hardwareHandwritingPrimed: Boolean): UpdateMode {
        return UpdateMode.HAND_WRITING_REPAINT_MODE
    }

    @JvmStatic
    fun shouldPauseRawDrawingForFullRefresh(): Boolean = false

    @JvmStatic
    fun shouldPauseRawDrawingRenderForToolPopup(): Boolean = false

    @JvmStatic
    fun shouldPrimeHandwritingAfterFullRefresh(): Boolean = true

    @JvmStatic
    fun useSingleHardwareGcForFullRefresh(): Boolean = true

    @JvmStatic
    fun useNativeNonFocusableToolPopups(): Boolean = true

    @JvmStatic
    fun shouldResetImmediatelyAfterPartialPost(): Boolean = false
}
