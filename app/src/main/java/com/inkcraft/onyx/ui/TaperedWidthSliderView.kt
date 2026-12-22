package com.inkcraft.onyx.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import kotlin.math.roundToInt

/**
 * High-contrast monochrome Boox-style tapered line-width slider:
 * draws a crisp black tapered wedge (needle-thin left to thick rounded right)
 * with a white circular thumb outlined in black.
 */
class TaperedWidthSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    interface OnProgressChangeListener {
        fun onProgressChanged(progress: Int, fromUser: Boolean)
    }

    private var maxValue: Int = 100
    private var progressValue: Int = 0
    private var listener: OnProgressChangeListener? = null
    private var dragging: Boolean = false
    var useDirectEinkRefresh: Boolean = true

    private val wedgePath = Path()
    private val wedgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * resources.displayMetrics.density
    }

    fun setMax(max: Int) {
        maxValue = max.coerceAtLeast(1)
        if (progressValue > maxValue) {
            progressValue = maxValue
        }
        invalidate()
    }

    fun setProgress(progress: Int) {
        val clamped = progress.coerceIn(0, maxValue)
        if (clamped != progressValue) {
            progressValue = clamped
            invalidate()
        }
    }

    fun getProgress(): Int = progressValue

    fun setOnProgressChangeListener(listener: OnProgressChangeListener?) {
        this.listener = listener
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val thumbRadius = 11.5f * density
        val padH = thumbRadius + 4f * density
        val left = padH
        val right = (width - padH).coerceAtLeast(left + 10f)
        val cy = height * 0.5f

        val leftHalfH = 0.8f * density
        val rightHalfH = 7.2f * density

        // Draw crisp black tapered wedge with rounded thick right end
        wedgePath.reset()
        wedgePath.moveTo(left, cy - leftHalfH)
        wedgePath.lineTo(right - rightHalfH, cy - rightHalfH)
        wedgePath.arcTo(
            right - rightHalfH * 2f,
            cy - rightHalfH,
            right,
            cy + rightHalfH,
            -90f,
            180f,
            false,
        )
        wedgePath.lineTo(left, cy + leftHalfH)
        wedgePath.close()
        canvas.drawPath(wedgePath, wedgePaint)

        val frac = if (maxValue > 0) progressValue.toFloat() / maxValue.toFloat() else 0f
        val thumbX = left + (right - left) * frac.coerceIn(0f, 1f)
        canvas.drawCircle(thumbX, cy, thumbRadius, thumbFillPaint)
        canvas.drawCircle(thumbX, cy, thumbRadius, thumbStrokePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                if (useDirectEinkRefresh) {
                    runCatching {
                        EpdController.setViewDefaultUpdateMode(this, UpdateMode.HAND_WRITING_REPAINT_MODE)
                    }
                }
                updateFromTouchX(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    updateFromTouchX(event.x)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    updateFromTouchX(event.x)
                    dragging = false
                    if (useDirectEinkRefresh) {
                        runCatching {
                            EpdController.invalidate(this, UpdateMode.HAND_WRITING_REPAINT_MODE)
                        }
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromTouchX(x: Float) {
        val density = resources.displayMetrics.density
        val padH = 15.5f * density
        val left = padH
        val right = (width - padH).coerceAtLeast(left + 10f)
        val frac = ((x - left) / (right - left)).coerceIn(0f, 1f)
        val next = (frac * maxValue).roundToInt().coerceIn(0, maxValue)
        if (next != progressValue) {
            progressValue = next
            invalidate()
            listener?.onProgressChanged(progressValue, true)
        }
    }
}
