package com.inkcraft.onyx.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/**
 * Full-canvas touch interceptor for in-canvas floating popovers (Pen Settings & Eraser Settings).
 *
 * Stays permanently laid out (`View.VISIBLE`) inside `surfaceView_root` with `dispatchDraw`
 * suppressed and descendant invalidations swallowed so opening, interacting with, or dismissing
 * a popover NEVER creates a `PopupWindow`, NEVER triggers `ViewRootImpl` draw/focus changes,
 * and NEVER calls `leaveScribbleMode()` / `PEN_PAUSE(3)`.
 */
class CanvasPopoverBackdrop @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    var activeCard: CanvasOverlayHost? = null
        private set

    var onOutsideTap: (() -> Unit)? = null

    private var gestureStartedInsideCard: Boolean = false

    fun setActiveCard(card: CanvasOverlayHost?) {
        activeCard = card
        gestureStartedInsideCard = false
    }

    fun isPopoverOpen(): Boolean = activeCard != null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val card = activeCard ?: return false
        val x = ev.x
        val y = ev.y
        val insideCard = x >= card.left && x <= card.right && y >= card.top && y <= card.bottom

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!insideCard) {
                    gestureStartedInsideCard = false
                    onOutsideTap?.invoke()
                    return true
                }
                gestureStartedInsideCard = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val handled = if (gestureStartedInsideCard) {
                    dispatchToActiveCard(card, ev)
                } else {
                    true
                }
                gestureStartedInsideCard = false
                return handled
            }
            else -> {
                if (!gestureStartedInsideCard) {
                    return true
                }
            }
        }
        return dispatchToActiveCard(card, ev)
    }

    private fun dispatchToActiveCard(card: CanvasOverlayHost, ev: MotionEvent): Boolean {
        val offsetX = -card.left.toFloat()
        val offsetY = -card.top.toFloat()
        ev.offsetLocation(offsetX, offsetY)
        return try {
            card.dispatchTouchEvent(ev)
            true
        } finally {
            ev.offsetLocation(-offsetX, -offsetY)
        }
    }

    @Suppress("DEPRECATION")
    override fun onDescendantInvalidated(child: View, target: View) {
        // Never propagate child invalidations to ViewRootImpl.
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun invalidateChildInParent(location: IntArray?, dirty: Rect?): android.view.ViewParent? {
        return null
    }

    override fun dispatchDraw(canvas: Canvas) {
        // Intentionally empty: active card renders onto SurfaceView via PenManager partial refresh.
    }
}
