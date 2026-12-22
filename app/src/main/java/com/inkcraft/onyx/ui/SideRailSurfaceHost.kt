package com.inkcraft.onyx.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.util.AttributeSet
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import com.inkcraft.onyx.model.EinkPartialRefreshMode
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import com.onyx.android.sdk.utils.CanvasUtils

/**
 * Renders the vertical Side Rail onto its own dedicated, non-overlapping [SurfaceView]
 * (`side_rail_surface`) using Onyx's flashless `UpdateMode.HAND_WRITING_REPAINT_MODE`.
 *
 * Why this eliminates BOTH Boox Go 10.3 bugs at once:
 *  1. While Onyx `TouchHelper` raw drawing (`PEN_DRAWING = 2`) is armed, SurfaceFlinger
 *     suppresses `ViewRootImpl` window updates — so normal Views on the Side Rail stay
 *     frozen (tool highlights & black Undo/Redo icons do not paint).
 *  2. Calling `setRawDrawingRenderEnabled(false)` (`PEN_PAUSE = 3`) unfreezes `ViewRootImpl`
 *     but causes Onyx's EPDC to flash-refresh the entire 1860x2480 screen.
 *  3. Posting the 106x2480 Side Rail directly to its own independent `SurfaceView` with
 *     `UpdateMode.HAND_WRITING_REPAINT_MODE` (the exact same hardware pipeline as partial
 *     pen-up refresh) bypasses `ViewRootImpl` completely: every tool tap, Undo/Redo state
 *     change, scroll, and page counter updates INSTANTLY while `PEN_DRAWING = 2` remains
 *     armed, with ZERO full-screen refresh across the A4 notebook canvas!
 */
class SideRailSurfaceHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private var targetSurface: SurfaceView? = null
    private var surfaceCallback: SurfaceHolder.Callback? = null
    private var surfaceValid: Boolean = false
    private var isCapturingOffscreen: Boolean = false
    private var blitPending: Boolean = false
    @Volatile
    private var hardwareHandwritingPrimed: Boolean = false
    private var appliedUpdateMode: UpdateMode? = null

    private var offscreenBitmap: Bitmap? = null
    private var offscreenCanvas: Canvas? = null
    private val srcRect = Rect()
    private val dstRect = Rect()

    private val blitRunnable = Runnable {
        blitPending = false
        blitNow()
    }

    /**
     * Synchronizes Side Rail's SurfaceView waveform with Onyx's actual SurfaceFlinger state:
     *  - `false` (after Full Refresh / modal dialog / startup before 1st physical stroke):
     *    `UpdateMode.DU` (fast 1-bit partial update with ZERO full-screen refresh).
     *  - `true` (after a physical stylus stroke has activated SurfaceFlinger's handwriting layer):
     *    `UpdateMode.HAND_WRITING_REPAINT_MODE` (bypasses scribble freeze with ZERO full-screen refresh).
     */
    fun setHardwareHandwritingPrimed(primed: Boolean) {
        if (hardwareHandwritingPrimed == primed) return
        hardwareHandwritingPrimed = primed
        val sv = targetSurface
        if (sv != null && surfaceValid) {
            val desired = EinkPartialRefreshMode.resolveUpdateMode(primed)
            if (appliedUpdateMode != desired) {
                appliedUpdateMode = desired
                runCatching { EpdController.setViewDefaultUpdateMode(sv, desired) }
            }
        }
    }

    fun attachSurfaceView(surfaceView: SurfaceView) {
        detachSurfaceView()
        targetSurface = surfaceView
        surfaceView.holder.setFormat(PixelFormat.OPAQUE)
        val callback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceValid = true
                appliedUpdateMode = null
                // Clear any initial ViewRootImpl draw over the SurfaceView punched hole once.
                (parent as? View)?.invalidate()
                super@SideRailSurfaceHost.invalidate()
                blitNow()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceValid = true
                blitNow()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceValid = false
                appliedUpdateMode = null
                cancelPendingBlit()
            }
        }
        surfaceCallback = callback
        surfaceView.holder.addCallback(callback)
        if (surfaceView.holder.surface?.isValid == true && surfaceView.width > 0 && surfaceView.height > 0) {
            surfaceValid = true
            scheduleSurfaceBlit()
        }
    }

    fun detachSurfaceView() {
        cancelPendingBlit()
        val sv = targetSurface
        val cb = surfaceCallback
        if (sv != null && cb != null) {
            runCatching { sv.holder.removeCallback(cb) }
        }
        targetSurface = null
        surfaceCallback = null
        surfaceValid = false
        appliedUpdateMode = null
    }

    fun release() {
        detachSurfaceView()
        recycleOffscreenBuffer()
    }

    /**
     * Requests a coalesced hardware blit of the Side Rail onto its dedicated SurfaceView.
     * Multiple mutations in one frame (e.g., old pen deselected + new pen selected + tints)
     * coalesce into a single ~0.5ms SurfaceView buffer post with zero ViewRootImpl refresh.
     */
    fun requestSurfaceBlit() {
        if (surfaceValid) {
            scheduleSurfaceBlit()
        } else {
            invalidate()
        }
    }

    fun blitImmediatelyIfReady() {
        if (!surfaceValid) {
            invalidate()
            return
        }
        cancelPendingBlit()
        blitNow()
    }

    private fun scheduleSurfaceBlit() {
        if (blitPending) return
        blitPending = true
        post(blitRunnable)
    }

    private fun cancelPendingBlit() {
        if (blitPending) {
            removeCallbacks(blitRunnable)
            blitPending = false
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (surfaceValid) {
            scheduleSurfaceBlit()
        }
    }

    @Suppress("DEPRECATION")
    override fun onDescendantInvalidated(child: View, target: View) {
        if (surfaceValid && !isCapturingOffscreen) {
            // Swallow invalidation before it propagates to ViewRootImpl (prevents full-window E-Ink sync!)
            scheduleSurfaceBlit()
            return
        }
        super.onDescendantInvalidated(child, target)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun invalidateChildInParent(location: IntArray?, dirty: Rect?): android.view.ViewParent? {
        if (surfaceValid && !isCapturingOffscreen) {
            scheduleSurfaceBlit()
            return null
        }
        return super.invalidateChildInParent(location, dirty)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (isCapturingOffscreen) {
            super.dispatchDraw(canvas)
            return
        }
        if (surfaceValid) {
            // Dedicated SurfaceView renders the Side Rail directly; skip ViewRootImpl draw pass.
            return
        }
        super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        cancelPendingBlit()
        recycleOffscreenBuffer()
        super.onDetachedFromWindow()
    }

    private fun blitNow() {
        val sv = targetSurface ?: return
        if (!surfaceValid || visibility != View.VISIBLE || sv.visibility != View.VISIBLE) return
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val holder = sv.holder
        val surface = holder.surface
        if (surface == null || !surface.isValid) return

        val bmp = ensureOffscreenBitmap(w, h) ?: return
        val offCanvas = offscreenCanvas ?: return

        bmp.eraseColor(Color.WHITE)
        isCapturingOffscreen = true
        try {
            super.dispatchDraw(offCanvas)
        } finally {
            isCapturingOffscreen = false
        }

        val desiredMode = EinkPartialRefreshMode.resolveUpdateMode(hardwareHandwritingPrimed)
        if (appliedUpdateMode != desiredMode) {
            appliedUpdateMode = desiredMode
            runCatching {
                EpdController.setViewDefaultUpdateMode(sv, desiredMode)
            }
        }
        val surfaceCanvas = try {
            CanvasUtils.lockHardwareCanvas(holder, null)
        } catch (t: Throwable) {
            null
        } ?: return

        try {
            srcRect.set(0, 0, bmp.width, bmp.height)
            dstRect.set(0, 0, surfaceCanvas.width, surfaceCanvas.height)
            surfaceCanvas.drawBitmap(bmp, srcRect, dstRect, null)
        } catch (t: Throwable) {
            t.printStackTrace()
        } finally {
            try {
                holder.unlockCanvasAndPost(surfaceCanvas)
            } catch (t: Throwable) {
                t.printStackTrace()
            }
        }
    }

    private fun ensureOffscreenBitmap(w: Int, h: Int): Bitmap? {
        val existing = offscreenBitmap
        if (existing != null && !existing.isRecycled && existing.width == w && existing.height == h) {
            return existing
        }
        recycleOffscreenBuffer()
        return try {
            val created = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            created.density = Bitmap.DENSITY_NONE
            val canvas = Canvas(created)
            canvas.density = Bitmap.DENSITY_NONE
            offscreenBitmap = created
            offscreenCanvas = canvas
            created
        } catch (t: Throwable) {
            t.printStackTrace()
            null
        }
    }

    private fun recycleOffscreenBuffer() {
        val bmp = offscreenBitmap
        offscreenBitmap = null
        offscreenCanvas = null
        if (bmp != null && !bmp.isRecycled) {
            bmp.recycle()
        }
    }
}
