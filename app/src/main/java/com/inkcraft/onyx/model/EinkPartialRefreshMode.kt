package com.inkcraft.onyx.model

import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Pure decision policy for Boox Go 10.3 (SDM680) E-Ink refresh behavior:
 *  1. Manual Full Refresh triggers ONE direct hardware GC pass (`EpdController.repaintEveryThing(UpdateMode.GC)`)
 *     matching Boox's own bottom-bar Full Refresh button — fast, sharp, zero extra flash, and zero
 *     `PEN_PAUSE` teardown.
 *  2. Pen Settings and Eraser Settings use native non-focusable `PopupWindow`s (`setFocusable(false)`,
 *     `setOutsideTouchable(true)`) so Android SystemUI never pops up the bottom navigation bar or
 *     triggers full-screen window focus refreshes on open/close.
 *  3. Lightweight Side Rail and Study Tape partial updates keep `HAND_WRITING_REPAINT_MODE` without
 *     calling `resetViewUpdateMode` immediately after `unlockCanvasAndPost`.
 */
object EinkPartialRefreshMode {

    @JvmStatic
    fun resolveUpdateMode(hardwareHandwritingPrimed: Boolean): UpdateMode {
        return UpdateMode.HAND_WRITING_REPAINT_MODE
    }

    @JvmStatic
    fun shouldPauseRawDrawingForFullRefresh(): Boolean = false

    @JvmStatic
    fun useSingleHardwareGcForFullRefresh(): Boolean = true

    @JvmStatic
    fun useNativeNonFocusableToolPopups(): Boolean = true

    @JvmStatic
    fun shouldResetImmediatelyAfterPartialPost(): Boolean = false
}
