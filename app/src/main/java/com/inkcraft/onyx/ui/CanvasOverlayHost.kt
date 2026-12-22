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
 * Hosts a compact floating action bar or in-canvas popover (Study Tape island, Pen Settings,
 * Eraser Settings) inside `surfaceViewRoot` WITHOUT ever drawing on `ViewRootImpl` or toggling
 * `View.GONE`/`VISIBLE`.
 *
 * Why this eliminates full-screen refreshes:
 *  1. Stays permanently laid out (`View.VISIBLE`) with `dispatchDraw` suppressed so Android never
 *     runs `ViewRootImpl.requestLayout()` or wakes the full-window E-Ink compositor.
 *  2. When inactive (`overlayActive == false`), `dispatchTouchEvent` returns `false` so every
 *     stylus and finger gesture passes straight through to the canvas underneath.
 *  3. When active (`overlayActive == true`), taps hit the real child buttons/sliders natively while
 *     the overlay's pixels are captured into a tight offscreen bitmap and composited into
 *     `SurfaceView` via `PenManager.showOrUpdateFloatingOverlayPartial()` while Onyx `PEN_DRAWING`
 *     stays armed — ZERO `PopupWindow`, ZERO `leaveScribbleMode`, ZERO full-screen refresh!
 */
class CanvasOverlayHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    var overlayActive: Boolean = false
        private set

    /**
     * When true, internal `requestLayout()` calls while active (e.g. RecyclerView bind or toggling
     * Charcoal texture / Move Eraser width rows) perform a self-contained local measure+layout on
     * this card WITHOUT propagating `requestLayout()` to `ViewRootImpl`!
     */
    var localRelayoutOnlyWhenActive: Boolean = false

    var onOverlayVisualChanged: (() -> Unit)? = null

    private var isCapturingOffscreen: Boolean = false
    private var visualNotifyPending: Boolean = false
    private var localRelayoutPending: Boolean = false
    private var preferredAnchorCenterY: Int? = null
    private var alignToRightEdge: Boolean = false

    private val visualNotifyRunnable = Runnable {
        visualNotifyPending = false
        if (overlayActive) {
            onOverlayVisualChanged?.invoke()
        }
    }

    private val localRelayoutRunnable = Runnable {
        localRelayoutPending = false
        performLocalRelayoutNow()
        if (overlayActive) {
            onOverlayVisualChanged?.invoke()
        }
    }

    fun setOverlayActive(active: Boolean) {
        if (overlayActive == active) return
        overlayActive = active
        if (!active) {
            cancelPendingVisualNotify()
            cancelPendingLocalRelayout()
        }
    }

    fun requestVisualRefresh() {
        scheduleVisualNotify()
    }

    fun clearPendingVisualNotify() {
        cancelPendingVisualNotify()
    }

    private fun forceLayoutTree(view: View) {
        view.forceLayout()
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                forceLayoutTree(view.getChildAt(i))
            }
        }
    }

    /**
     * Synchronously measures and lays out this card's entire subtree beside the Side Rail (near
     * [anchorCenterY] when provided) WITHOUT calling `ViewRootImpl.requestLayout()`.
     */
    fun performLocalRelayoutNow(
        anchorCenterY: Int? = preferredAnchorCenterY,
        alignRight: Boolean = alignToRightEdge,
    ) {
        preferredAnchorCenterY = anchorCenterY
        alignToRightEdge = alignRight
        val parentView = parent as? View ?: return
        val parentW = parentView.width
        val parentH = parentView.height
        if (parentW <= 0 || parentH <= 0) return
        val padH = (12 * resources.displayMetrics.density).toInt()
        val padV = (14 * resources.displayMetrics.density).toInt()
        val targetW = (if (width > 0) width else layoutParams?.width ?: 0)
            .coerceIn(1, (parentW - padH * 2).coerceAtLeast(1))
        val maxH = (parentH - padV * 2).coerceAtLeast(100)
        forceLayoutTree(this)
        val wSpec = MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY)
        val hSpec = MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)
        measure(wSpec, hSpec)
        val measuredH = measuredHeight.coerceIn(1, maxH)
        val newLeft = if (alignRight) {
            (parentW - targetW - padH).coerceAtLeast(padH)
        } else {
            padH
        }
        val desiredTop = if (anchorCenterY != null) {
            anchorCenterY - measuredH / 2
        } else {
            (parentH - measuredH) / 2
        }
        val newTop = desiredTop.coerceIn(padV, (parentH - measuredH - padV).coerceAtLeast(padV))
        layout(newLeft, newTop, newLeft + targetW, newTop + measuredH)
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

    private fun scheduleLocalRelayout() {
        if (localRelayoutPending) return
        localRelayoutPending = true
        post(localRelayoutRunnable)
    }

    private fun cancelPendingLocalRelayout() {
        if (localRelayoutPending) {
            removeCallbacks(localRelayoutRunnable)
            localRelayoutPending = false
        }
    }

    override fun requestLayout() {
        if (localRelayoutOnlyWhenActive && isLaidOut && width > 0 && height > 0) {
            // Keep local layout flag accurate without propagating requestLayout() to ViewRootImpl!
            forceLayout()
            if (overlayActive) {
                scheduleLocalRelayout()
            }
            return
        }
        super.requestLayout()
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
        // onto SurfaceView via adaptive partial refresh instead.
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
        cancelPendingLocalRelayout()
        super.onDetachedFromWindow()
    }
}
