package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Fixed-width, zero-layout-pass, non-inverting E-Ink status pill for stylus proximity.
 *
 * Uses View-scoped UpdateMode.A2 (fast 1-bit monochrome update) and NEVER inverts the pill
 * background to solid black, eliminating Carta 1200 Regal anti-ghosting flashes & Top Bar shifts.
 */
class PenProximityIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    enum class State(val label: String, val dotFilled: Boolean, val textDark: Boolean) {
        AWAY("AWAY", false, false),
        NEAR("NEAR", true, true),
        DOWN("DOWN", true, true),
    }

    private var state: State = State.AWAY
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private val strokePx = 1.2f * density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeWidth = strokePx
    }

    private val dotFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }

    private val dotHollowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF666666.toInt()
        strokeWidth = 1.4f * density
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.DEFAULT_BOLD
        textSize = 10.5f * density
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        runCatching { EpdController.setViewDefaultUpdateMode(this, UpdateMode.DU) }
    }

    fun setState(next: State) {
        if (state == next) return
        state = next
        // Pure redraw inside this small fixed A2 view — ZERO requestLayout, ZERO Regal screen refresh!
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val inset = strokePx * 0.6f
        rect.set(inset, inset, w - inset, h - inset)
        val radius = h * 0.5f

        // Always white pill with crisp border — no large black inversion that triggers Regal flash!
        canvas.drawRoundRect(rect, radius, radius, bgPaint)
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val dotRadius = 3.6f * density
        val dotCx = 13f * density
        val dotCy = h * 0.5f
        if (state.dotFilled) {
            if (state == State.DOWN) {
                canvas.drawRect(
                    dotCx - dotRadius,
                    dotCy - dotRadius,
                    dotCx + dotRadius,
                    dotCy + dotRadius,
                    dotFillPaint,
                )
            } else {
                canvas.drawCircle(dotCx, dotCy, dotRadius, dotFillPaint)
            }
        } else {
            canvas.drawCircle(dotCx, dotCy, dotRadius, dotHollowPaint)
        }

        textPaint.color = if (state.textDark) Color.BLACK else 0xFF666666.toInt()
        val fm = textPaint.fontMetrics
        val baseline = (h - fm.ascent - fm.descent) * 0.5f
        canvas.drawText(state.label, dotCx + dotRadius + 6f * density, baseline, textPaint)
    }
}
