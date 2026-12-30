package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Interactive full-width 2-finger scrollable & pinch-zoomable E-Ink viewer for the Top Half
 * of Notes Alternative's 50/50 Top-Bottom Split Screen mode.
 *
 * Fits the reference notebook/PDF page to 100% width by default so textbook problems & notes
 * remain large and sharp in a half-screen pane; pan & zoom strictly with 2 fingers (1 finger
 * taps/drags or accidental palm resting never move or reset the reference page).
 */
class SplitNotebookPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var pageBitmap: Bitmap? = null
    private val drawMatrix = Matrix()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    private var baseScale = 1f
    private var userScale = 1f
    private var offsetX = 0f
    private var offsetY = 0f

    private var isTwoFingerGesturing = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var lastSpan = 0f

    fun setPageBitmap(bitmap: Bitmap?) {
        val old = pageBitmap
        pageBitmap = bitmap
        if (old != null && old !== bitmap && !old.isRecycled) {
            old.recycle()
        }
        recomputeBaseScale(resetScroll = true)
        invalidate()
        runCatching { EpdController.invalidate(this, UpdateMode.DU) }
    }

    fun releaseBitmap() {
        val old = pageBitmap
        pageBitmap = null
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeBaseScale(resetScroll = false)
    }

    private fun recomputeBaseScale(resetScroll: Boolean) {
        val bmp = pageBitmap
        if (bmp == null || bmp.isRecycled || width <= 0 || height <= 0) return
        // Width-fit by default so portrait PDFs & notes fill the full width of the top 50% pane!
        baseScale = width.toFloat() / bmp.width.toFloat()
        if (resetScroll) {
            userScale = 1f
            offsetX = 0f
            offsetY = 0f
        }
        clampOffsets()
    }

    private fun clampOffsets() {
        val bmp = pageBitmap
        if (bmp == null || bmp.isRecycled || width <= 0 || height <= 0) return
        val totalScale = baseScale * userScale
        val contentW = bmp.width * totalScale
        val contentH = bmp.height * totalScale

        offsetX = if (contentW <= width) {
            (width - contentW) * 0.5f
        } else {
            offsetX.coerceIn(width - contentW, 0f)
        }

        offsetY = if (contentH <= height) {
            (height - contentH) * 0.5f
        } else {
            offsetY.coerceIn(height - contentH, 0f)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Ignore stylus/eraser so accidental pen hover/tap never shifts the top reference pane
        for (i in 0 until event.pointerCount) {
            val tool = event.getToolType(i)
            if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) {
                return true
            }
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = span.coerceAtLeast(10f)
                    if (!isTwoFingerGesturing) {
                        isTwoFingerGesturing = true
                        runCatching { EpdController.applyTransientUpdate(UpdateMode.ANIMATION_QUALITY) }
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                // Strictly require 2 fingers to pan and/or pinch-zoom
                if (isTwoFingerGesturing && event.pointerCount >= 2) {
                    val (fx, fy, span) = computeFocusAndSpan(event)
                    val safePrevSpan = lastSpan.coerceAtLeast(10f)
                    val safeSpan = span.coerceAtLeast(10f)
                    val rawScaleFactor = (safeSpan / safePrevSpan).coerceIn(0.75f, 1.35f)
                    val scaleFactor = if (userScale <= 1.005f && abs(rawScaleFactor - 1f) < 0.014f) {
                        1f
                    } else {
                        rawScaleFactor
                    }
                    val panDx = fx - lastFocusX
                    val panDy = fy - lastFocusY
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = safeSpan

                    val prevScale = userScale
                    val nextScale = (userScale * scaleFactor).coerceIn(1f, 3.5f)
                    val ratio = nextScale / prevScale
                    offsetX = fx - (fx - offsetX) * ratio + panDx
                    offsetY = fy - (fy - offsetY) * ratio + panDy
                    userScale = nextScale
                    clampOffsets()
                    invalidate()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // If >= 2 pointers remain, re-anchor focus to the remaining pointers cleanly
                val remaining = event.pointerCount - 1
                if (isTwoFingerGesturing && remaining >= 2) {
                    val (fx, fy, span) = computeFocusAndSpan(event, skipIndex = event.actionIndex)
                    lastFocusX = fx
                    lastFocusY = fy
                    lastSpan = span.coerceAtLeast(10f)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isTwoFingerGesturing) {
                    isTwoFingerGesturing = false
                    runCatching {
                        EpdController.clearTransientUpdate(false)
                        EpdController.invalidate(this, UpdateMode.REGAL)
                    }
                }
            }
        }
        return true
    }

    private fun computeFocusAndSpan(event: MotionEvent, skipIndex: Int = -1): Triple<Float, Float, Float> {
        var count = 0
        var sumX = 0f
        var sumY = 0f
        for (i in 0 until event.pointerCount) {
            if (i == skipIndex) continue
            sumX += event.getX(i)
            sumY += event.getY(i)
            count++
        }
        if (count == 0) return Triple(0f, 0f, 10f)
        val fx = sumX / count
        val fy = sumY / count
        var sumDist = 0f
        for (i in 0 until event.pointerCount) {
            if (i == skipIndex) continue
            sumDist += hypot(event.getX(i) - fx, event.getY(i) - fy)
        }
        val span = (sumDist / count) * 2f
        return Triple(fx, fy, span)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        val bmp = pageBitmap ?: return
        if (bmp.isRecycled) return
        val totalScale = max(0.05f, baseScale * userScale)
        drawMatrix.reset()
        drawMatrix.postScale(totalScale, totalScale)
        drawMatrix.postTranslate(offsetX, offsetY)
        canvas.drawBitmap(bmp, drawMatrix, bmpPaint)
    }
}
