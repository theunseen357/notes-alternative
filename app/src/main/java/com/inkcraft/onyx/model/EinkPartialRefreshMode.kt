package com.inkcraft.onyx.model

import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Pure decision policy for Boox Go 10.3 (SDM680) partial SurfaceView E-Ink refreshes
 * (`SideRailSurfaceHost` and `PenManager.refreshPartial`).
 *
 * Hardware behavior verified on Boox Go 10.3:
 *  - After `setRawDrawingRenderEnabled(false)` (`leaveScribbleMode` + `PEN_PAUSE = 3`),
 *    e.g. following manual Full Refresh or a modal dialog, `SFTouchRender` re-arms
 *    `PEN_DRAWING = 2` while leaving `enablePost = 1` until a physical stylus stroke begins.
 *    Posting `UpdateMode.HAND_WRITING_REPAINT_MODE` while NO hardware handwriting overlay
 *    session is active causes SurfaceFlinger to fall back to a full-screen refresh on EVERY tap.
 *    Using sticky `UpdateMode.DU` before the first physical stroke refreshes ONLY the changed
 *    pixels with ZERO full-screen flash.
 *  - Once a physical stylus stroke begins (`hardwareHandwritingPrimed == true`), SurfaceFlinger
 *    enters its active hardware handwriting session, where `UpdateMode.HAND_WRITING_REPAINT_MODE`
 *    bypasses the handwriting freeze and performs zero-flash partial updates instantaneously.
 */
object EinkPartialRefreshMode {

    @JvmStatic
    fun resolveUpdateMode(hardwareHandwritingPrimed: Boolean): UpdateMode {
        return if (hardwareHandwritingPrimed) {
            UpdateMode.HAND_WRITING_REPAINT_MODE
        } else {
            UpdateMode.DU
        }
    }

    /**
     * Never call `EpdController.resetViewUpdateMode(surfaceView)` immediately after
     * `holder.unlockCanvasAndPost(canvas)`: on API 29+ (`lockHardwareCanvas`), GPU submission via
     * `RenderThread` / `BLASTBufferQueue` is asynchronous, so resetting immediately races ahead
     * of SurfaceFlinger latching the frame and reverts the waveform to Regal/GC.
     */
    @JvmStatic
    fun shouldResetImmediatelyAfterPartialPost(): Boolean = false
}
