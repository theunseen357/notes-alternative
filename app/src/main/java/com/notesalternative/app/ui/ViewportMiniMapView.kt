package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.notesalternative.app.model.ViewportState
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lightweight, monochrome Paper-Editorial corner mini-map displayed ONLY while actively
 * panning or zooming above 108% zoom (and disappearing automatically the instant fingers lift).
 */
class ViewportMiniMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var miniMapRect = ViewportState.MiniMapRect(0f, 0f, 1f, 1f)
    private var zoomPercent: Int = 100

    private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(190, 190, 190)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val viewportFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(46, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val viewportStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val cardRect = RectF()
    private val pageFrameRect = RectF()
    private val vpRect = RectF()
    private val badgeRect = RectF()

    fun updateViewport(vp: ViewportState, viewW: Float, viewH: Float, contentH: Float) {
        val nextRect = vp.computeMiniMapRect(viewW, viewH, contentH)
        val nextPct = (vp.scale * 100f).roundToInt().coerceIn(100, 400)
        miniMapRect = nextRect
        zoomPercent = nextPct
        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
        invalidate()
    }

    fun hide() {
        if (visibility != GONE) {
            visibility = GONE
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 24f || h < 24f) return

        val dp = resources.displayMetrics.density
        val pad = 1.5f * dp
        cardRect.set(pad, pad, w - pad, h - pad)
        val corner = 6f * dp
        canvas.drawRoundRect(cardRect, corner, corner, cardFillPaint)
        cardBorderPaint.strokeWidth = 1.5f * dp
        canvas.drawRoundRect(cardRect, corner, corner, cardBorderPaint)

        val badgeH = 19f * dp
        val inset = 6f * dp
        pageFrameRect.set(
            cardRect.left + inset,
            cardRect.top + inset,
            cardRect.right - inset,
            (cardRect.bottom - badgeH - inset).coerceAtLeast(cardRect.top + inset + 12f),
        )
        canvas.drawRect(pageFrameRect, guidePaint)
        // Subtle center crosshairs inside page frame
        canvas.drawLine(
            pageFrameRect.centerX(),
            pageFrameRect.top,
            pageFrameRect.centerX(),
            pageFrameRect.bottom,
            guidePaint,
        )
        canvas.drawLine(
            pageFrameRect.left,
            pageFrameRect.centerY(),
            pageFrameRect.right,
            pageFrameRect.centerY(),
            guidePaint,
        )

        val pw = pageFrameRect.width()
        val ph = pageFrameRect.height()
        val minBoxH = max(5f * dp, ph * 0.07f)
        val minBoxW = max(5f * dp, pw * 0.08f)
        var vl = pageFrameRect.left + miniMapRect.leftFrac * pw
        var vr = pageFrameRect.left + miniMapRect.rightFrac * pw
        var vt = pageFrameRect.top + miniMapRect.topFrac * ph
        var vb = pageFrameRect.top + miniMapRect.bottomFrac * ph
        if (vr - vl < minBoxW) {
            val mid = (vl + vr) * 0.5f
            vl = (mid - minBoxW * 0.5f).coerceIn(pageFrameRect.left, pageFrameRect.right - minBoxW)
            vr = vl + minBoxW
        }
        if (vb - vt < minBoxH) {
            val mid = (vt + vb) * 0.5f
            vt = (mid - minBoxH * 0.5f).coerceIn(pageFrameRect.top, pageFrameRect.bottom - minBoxH)
            vb = vt + minBoxH
        }
        vpRect.set(vl, vt, vr, vb)
        canvas.drawRect(vpRect, viewportFillPaint)
        viewportStrokePaint.strokeWidth = 1.6f * dp
        canvas.drawRect(vpRect, viewportStrokePaint)

        // Bottom monochrome zoom badge
        badgeRect.set(
            cardRect.left + inset,
            pageFrameRect.bottom + 3f * dp,
            cardRect.right - inset,
            cardRect.bottom - 3f * dp,
        )
        canvas.drawRoundRect(badgeRect, 3.5f * dp, 3.5f * dp, badgeBgPaint)
        badgeTextPaint.textSize = 10f * dp
        val fm = badgeTextPaint.fontMetrics
        val baseline = badgeRect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText("$zoomPercent%", badgeRect.centerX(), baseline, badgeTextPaint)
    }
}
