package com.notesalternative.app.ui

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * Interactive Split Screen Divider & Bottom-Pane Control Bar container.
 *
 * Allows BOTH EMR stylus and capacitive finger touches to:
 *  - Tap any child control (`<`, page pill, `>`, `Snip`, `Swap`, `Close`, notebook title) cleanly.
 *  - Drag vertically anywhere across the bar or its top grab grip to smoothly resize the Top/Bottom
 *    split ratio without leaking stray raw ink onto the underlying SurfaceView.
 *  - Double-tap the grab grip/bar background to snap instantly back to 50% / 50%.
 */
class SplitDividerBarLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    var onStylusContactDown: (() -> Unit)? = null
    var onStylusTapUpWithoutDrag: (() -> Unit)? = null
    var onDragStart: ((startRawY: Float) -> Unit)? = null
    var onDragMove: ((deltaRawY: Float) -> Unit)? = null
    var onDragEnd: ((deltaRawY: Float, commit: Boolean) -> Unit)? = null
    var onDoubleTapReset: (() -> Unit)? = null

    private val dragSlopPx: Float = 9f * resources.displayMetrics.density
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downRawX: Float = 0f
    private var downRawY: Float = 0f
    private var lastRawY: Float = 0f
    private var isDragging: Boolean = false
    private var isStylusGesture: Boolean = false
    private var lastBgTapUptimeMs: Long = 0L
    private var lastBgTapRawX: Float = 0f

    private fun isStylusTool(event: MotionEvent, index: Int): Boolean {
        if (index !in 0 until event.pointerCount) return false
        val tool = event.getToolType(index)
        return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastRawY = ev.rawY
                isDragging = false
                isStylusGesture = isStylusTool(ev, 0)
                if (isStylusGesture) {
                    onStylusContactDown?.invoke()
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDragging) return true
                val dy = abs(ev.rawY - downRawY)
                val dx = abs(ev.rawX - downRawX)
                if (dy >= dragSlopPx && dy >= dx * 0.85f) {
                    isDragging = true
                    lastRawY = ev.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onDragStart?.invoke(downRawY)
                    onDragMove?.invoke(ev.rawY - downRawY)
                    return true
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasStylus = isStylusGesture
                val wasDragging = isDragging
                activePointerId = MotionEvent.INVALID_POINTER_ID
                isDragging = false
                isStylusGesture = false
                if (!wasDragging && wasStylus) {
                    onStylusTapUpWithoutDrag?.invoke()
                }
                return false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawY = event.rawY
                isDragging = false
                if (!isStylusGesture) {
                    isStylusGesture = isStylusTool(event, 0)
                    if (isStylusGesture) {
                        onStylusContactDown?.invoke()
                    }
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dy = abs(event.rawY - downRawY)
                if (!isDragging && dy >= dragSlopPx) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onDragStart?.invoke(downRawY)
                }
                if (isDragging) {
                    lastRawY = event.rawY
                    onDragMove?.invoke(event.rawY - downRawY)
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val commit = event.actionMasked == MotionEvent.ACTION_UP
                val wasDragging = isDragging
                val wasStylus = isStylusGesture
                val finalDelta = if (commit) event.rawY - downRawY else lastRawY - downRawY
                isDragging = false
                isStylusGesture = false
                activePointerId = MotionEvent.INVALID_POINTER_ID

                if (wasDragging) {
                    onDragEnd?.invoke(finalDelta, commit)
                } else {
                    if (commit) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastBgTapUptimeMs in 30L..360L &&
                            abs(event.rawX - lastBgTapRawX) <= 64f * resources.displayMetrics.density
                        ) {
                            lastBgTapUptimeMs = 0L
                            onDoubleTapReset?.invoke()
                            return true
                        }
                        lastBgTapUptimeMs = now
                        lastBgTapRawX = event.rawX
                    }
                    if (wasStylus) {
                        onStylusTapUpWithoutDrag?.invoke()
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
