package com.inkcraft.onyx.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/**
 * Hosts a compact floating action bar (such as the Study Tape island) inside `surfaceViewRoot`
 * WITHOUT ever drawing on `ViewRootImpl` or toggling `View.GONE`/`VISIBLE`.
 *
 * Why this eliminates full-screen refreshes when entering/exiting Study Tape:
 *  1. Stays permanently laid out (`View.VISIBLE`) with `dispatchDraw` suppressed so Android never
 *     runs `ViewRootImpl.requestLayout()` or wakes the full-window E-Ink compositor.
 *  2. When inactive (`overlayActive == false`), `dispatchTouchEvent` returns `false` so every
 *     stylus and finger gesture passes straight through to the canvas underneath.
 *  3. When active (`overlayActive == true`), taps hit the real child buttons natively while the
 *     bar's pixels are captured into a tiny offscreen bitmap and composited into `SurfaceView`
 *     via `PenManager.showOrUpdateFloatingOverlayPartial()` in `HAND_WRITING_REPAINT_MODE`
 *     while Onyx hardware scribble mode (`enablePost = 0`, `PEN_DRAWING = 2`) stays locked!
 */
class CanvasOverlayHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    var overlayActive: Boolean = false
        private set

    var onOverlayVisualChanged: (() -> Unit)? = null

    private var isCapturingOffscreen: Boolean = false
    private var visualNotifyPending: Boolean = false

    private val visualNotifyRunnable = Runnable {
        visualNotifyPending = false
        if (overlayActive) {
            onOverlayVisualChanged?.invoke()
        }
    }

    fun setOverlayActive(active: Boolean) {
        if (overlayActive == active) return
        overlayActive = active
        if (!active) {
            cancelPendingVisualNotify()
        }
    }

    private fun scheduleVisualNotify() {
        if (!overlayActive || visualNotifyPending) return
        visualNotifyPending = true
        post(visualNotifyRunnable)
    }

    private fun cancelPendingVisualNotify() {
        if (visualNotifyPending) {
            removeCallbacks(visualNotifyRunnable)
            visualNotifyPending = false
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!overlayActive) return false
        return super.dispatchTouchEvent(ev)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (overlayActive && changed) {
            scheduleVisualNotify()
        }
    }

    @Suppress("DEPRECATION")
    override fun onDescendantInvalidated(child: View, target: View) {
        if (!isCapturingOffscreen) {
            // Swallow invalidation before ViewRootImpl sees it so the A4 canvas never full-refreshes!
            scheduleVisualNotify()
            return
        }
        super.onDescendantInvalidated(child, target)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun invalidateChildInParent(location: IntArray?, dirty: Rect?): android.view.ViewParent? {
        if (!isCapturingOffscreen) {
            scheduleVisualNotify()
            return null
        }
        return super.invalidateChildInParent(location, dirty)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (isCapturingOffscreen) {
            super.dispatchDraw(canvas)
        }
        // Intentionally skip ViewRootImpl draw pass — PenManager composites our tiny snapshot
        // onto SurfaceView inside HAND_WRITING_REPAINT_MODE instead.
    }

    /**
     * Captures a fresh snapshot bitmap of this overlay together with its bounds in parent
     * (`surfaceViewRoot` / `surfaceView`) coordinates. Caller (PenManager) takes ownership of
     * the returned [Bitmap].
     */
    fun captureSnapshotInParent(): Pair<Bitmap, Rect>? {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return null
        val bmp = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                density = Bitmap.DENSITY_NONE
            }
        } catch (t: Throwable) {
            t.printStackTrace()
            return null
        }
        bmp.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bmp).apply { density = Bitmap.DENSITY_NONE }
        isCapturingOffscreen = true
        try {
            super.dispatchDraw(canvas)
        } finally {
            isCapturingOffscreen = false
        }
        return bmp to Rect(left, top, right, bottom)
    }

    override fun onDetachedFromWindow() {
        cancelPendingVisualNotify()
        super.onDetachedFromWindow()
    }
}
