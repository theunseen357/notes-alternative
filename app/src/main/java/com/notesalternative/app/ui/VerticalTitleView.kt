package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Crisp monochrome book-spine notebook title rendered rotated -90° (bottom-to-top)
 * inside the fixed-width vertical Side Rail. Automatically clamps text size to the
 * rail width (so Extra Large UI Scale never clips glyphs) and cleanly ellipsizes
 * long titles to fit the available vertical span.
 */
class VerticalTitleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = 0.03f
        textAlign = Paint.Align.CENTER
    }

    var title: String = "Untitled Notebook"
        set(value) {
            val cleaned = value.trim().ifEmpty { "Untitled Notebook" }
            if (field == cleaned) return
            field = cleaned
            contentDescription = cleaned
            invalidate()
            runCatching { EpdController.invalidate(this, UpdateMode.DU) }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availW = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        val availH = (height - paddingTop - paddingBottom).coerceAtLeast(1)
        if (availW <= 4 || availH <= 16) return

        // Size text cleanly relative to physical rail width (fits nicely inside 106px at all UI scales)
        val desiredPx = resources.displayMetrics.scaledDensity * 11.5f
        val maxFitWidthPx = availW * 0.42f
        textPaint.textSize = desiredPx.coerceIn(14f, maxFitWidthPx.coerceAtLeast(14f))

        val ellipsized = TextUtils.ellipsize(
            title,
            textPaint,
            availH.toFloat(),
            TextUtils.TruncateAt.END,
        ).toString()

        val cx = paddingLeft + availW * 0.5f
        val cy = paddingTop + availH * 0.5f
        val fm = textPaint.fontMetrics
        val baselineOffset = -(fm.ascent + fm.descent) * 0.5f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(-90f)
        canvas.drawText(ellipsized, 0f, baselineOffset, textPaint)
        canvas.restore()
    }
}
