package com.inkcraft.onyx.model

import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Pure decision policy for Boox Go 10.3 (SDM680) E-Ink refresh behavior:
 *  1. Manual Full Refresh uses Boox's original full GC refresh (`setRawDrawingRenderEnabled(false)`,
 *     `NormalRenderer` full-grayscale redraw, `EpdController.repaintEveryThing(UpdateMode.GC)` +
 *     `EpdController.invalidate(window.decorView, UpdateMode.GC)`).
 *  2. Pen Settings and Eraser Settings use Boox's native Android `PopupWindow` (`PenSettingPopup` /
 *     `EraseSettingPopup`) so Boox's native compositor handles opening and closing cleanly.
 *  3. Lightweight Side Rail and Study Tape partial updates keep `HAND_WRITING_REPAINT_MODE` without
 *     calling `resetViewUpdateMode` immediately after `unlockCanvasAndPost`.
 */
object EinkPartialRefreshMode {

    @JvmStatic
    fun resolveUpdateMode(hardwareHandwritingPrimed: Boolean): UpdateMode {
        return UpdateMode.HAND_WRITING_REPAINT_MODE
    }

    @JvmStatic
    fun shouldPauseRawDrawingForFullRefresh(): Boolean = true

    @JvmStatic
    fun useNativeBooxToolPopups(): Boolean = true

    @JvmStatic
    fun shouldResetImmediatelyAfterPartialPost(): Boolean = false
}
