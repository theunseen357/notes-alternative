package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView
import com.notesalternative.app.model.EinkScrollRailMath
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * Pure Canvas-rendered monochrome E-Ink vertical scroll rail.
 *
 * Unlike Android's built-in ScrollBarDrawable (which inherits `colorControlNormal` and OEM E-Ink
 * contrast tinting, causing black-on-black bars on Boox devices), this view paints an explicit:
 *  - Pure white (#FFFFFF) track capsule with a crisp dark border (#222222)
 *  - Solid pitch-black (#000000) rounded thumb inset cleanly inside the white track with a
 *    visible white margin all around so thumb vs. track contrast is 100% unmistakable on E-Ink.
 *
 * Supports direct tap and drag along the rail to jump smoothly through long settings sheets,
 * and auto-hides (`View.GONE`) whenever all content fits without scrolling.
 */
class EinkScrollRailView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val dp = resources.displayMetrics.density
    private val trackWidthPx = 9f * dp
    private val trackPaddingVPx = 8f * dp
    private val trackStrokeWidthPx = (1.25f * dp).coerceAtLeast(1.5f)
    private val thumbInsetPx = (2.2f * dp).coerceAtLeast(2.5f)
    private val minThumbHeightPx = 28f * dp

    private val trackFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val trackBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF222222.toInt()
        style = Paint.Style.STROKE
        strokeWidth = trackStrokeWidthPx
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }

    private val trackRect = RectF()
    private val thumbRect = RectF()

    private var attachedScrollView: ScrollView? = null
    private var rootToInvalidate: View? = null
    private var lastViewportHeight: Int = 0
    private var lastContentHeight: Int = 0
    private var lastScrollY: Int = 0
    private var isDragging: Boolean = false

    fun attachTo(scrollView: ScrollView, invalidateRoot: View? = null) {
        attachedScrollView = scrollView
        rootToInvalidate = invalidateRoot
        scrollView.isVerticalScrollBarEnabled = false
        syncFromScrollView(invalidateEink = false)
    }

    fun syncFromScrollView(invalidateEink: Boolean = false) {
        val sv = attachedScrollView ?: return
        val child = sv.getChildAt(0)
        val vpH = sv.height
        val contentH = child?.height ?: 0
        val sy = sv.scrollY
        val scrollable = vpH > 0 && contentH > vpH + 4
        val targetVis = if (scrollable) VISIBLE else GONE
        val visChanged = visibility != targetVis
        if (visChanged) {
            visibility = targetVis
        }
        val stateChanged = visChanged ||
            vpH != lastViewportHeight ||
            contentH != lastContentHeight ||
            sy != lastScrollY
        lastViewportHeight = vpH
        lastContentHeight = contentH
        lastScrollY = sy
        if (stateChanged && scrollable) {
            invalidate()
            if (invalidateEink) {
                runCatching { EpdController.invalidate(this, UpdateMode.DU) }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultW = (18f * dp).toInt()
        val measuredW = resolveSize(defaultW, widthMeasureSpec)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        // Never inflate the parent LinearLayout during UNSPECIFIED sheet-height measurement
        val measuredH = if (hMode == MeasureSpec.UNSPECIFIED) 0 else hSize
        setMeasuredDimension(measuredW, measuredH)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val top = trackPaddingVPx
        val bottom = (height - trackPaddingVPx).coerceAtLeast(top + 8f)
        val innerTop = top + thumbInsetPx
        val innerBottom = (bottom - thumbInsetPx).coerceAtLeast(innerTop + 4f)

        val thumb = EinkScrollRailMath.computeThumbGeometry(
            trackTop = innerTop,
            trackBottom = innerBottom,
            viewportHeight = lastViewportHeight,
            contentHeight = lastContentHeight,
            scrollY = lastScrollY,
            minThumbHeight = minThumbHeightPx,
        ) ?: return

        val cx = width * 0.5f
        val halfTrack = (trackWidthPx * 0.5f).coerceAtMost(cx - trackStrokeWidthPx)
        trackRect.set(cx - halfTrack, top, cx + halfTrack, bottom)
        val trackRadius = halfTrack

        // 1. Clean pure-white track interior + crisp dark outline (immune to OEM scrollbar tinting!)
        canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackFillPaint)
        canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackBorderPaint)

        // 2. Solid pitch-black thumb inset cleanly with white gap on all sides
        val thumbHalfW = (halfTrack - thumbInsetPx).coerceAtLeast(1.5f * dp)
        thumbRect.set(cx - thumbHalfW, thumb.top, cx + thumbHalfW, thumb.bottom)
        canvas.drawRoundRect(thumbRect, thumbHalfW, thumbHalfW, thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val sv = attachedScrollView ?: return false
        val child = sv.getChildAt(0) ?: return false
        val vpH = sv.height
        val contentH = child.height
        if (vpH <= 0 || contentH <= vpH + 4) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                scrollToTouchY(sv, vpH, contentH, event.y, invalidateRoot = false)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                scrollToTouchY(sv, vpH, contentH, event.y, invalidateRoot = false)
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> {
                if (!isDragging) return false
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                scrollToTouchY(sv, vpH, contentH, event.y, invalidateRoot = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun scrollToTouchY(
        sv: ScrollView,
        vpH: Int,
        contentH: Int,
        touchY: Float,
        invalidateRoot: Boolean,
    ) {
        val innerTop = trackPaddingVPx + thumbInsetPx
        val innerBottom = (height - trackPaddingVPx - thumbInsetPx).coerceAtLeast(innerTop + 4f)
        val currentThumb = EinkScrollRailMath.computeThumbGeometry(
            trackTop = innerTop,
            trackBottom = innerBottom,
            viewportHeight = vpH,
            contentHeight = contentH,
            scrollY = sv.scrollY,
            minThumbHeight = minThumbHeightPx,
        ) ?: return
        val targetY = EinkScrollRailMath.touchYToScrollY(
            touchY = touchY,
            trackTop = innerTop,
            trackBottom = innerBottom,
            thumbHeight = currentThumb.height,
            viewportHeight = vpH,
            contentHeight = contentH,
        )
        if (sv.scrollY != targetY) {
            sv.scrollTo(0, targetY)
        }
        syncFromScrollView(invalidateEink = !invalidateRoot)
        if (invalidateRoot) {
            val target = rootToInvalidate ?: sv
            target.invalidate()
            runCatching { EpdController.invalidate(target, UpdateMode.DU) }
        }
    }
}
