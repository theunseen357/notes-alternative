package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure monochrome E-Ink crop selection overlay for PDF & Notebook Page Snipping.
 * Deliberately avoids full-screen semi-transparent gray dimming (which causes muddy E-Ink dithering)
 * and renders a razor-sharp high-contrast frame + corner handles with fast DU drag updates.
 */
class CropOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private enum class DragMode { NONE, NEW_BOX, MOVE, TL, TR, BL, BR }

    private var pdfBounds = RectF()
    private val cropRect = RectF()
    private var hasCrop = false
    private var dragMode = DragMode.NONE
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f

    var onCropChanged: ((Boolean) -> Unit)? = null

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    fun setPdfContentBounds(bounds: RectF) {
        pdfBounds.set(bounds)
        if (!hasCrop && bounds.width() > 60f && bounds.height() > 60f) {
            val mx = bounds.width() * 0.12f
            val my = bounds.height() * 0.18f
            cropRect.set(bounds.left + mx, bounds.top + my, bounds.right - mx, bounds.top + my + bounds.height() * 0.28f)
            hasCrop = true
            onCropChanged?.invoke(true)
        }
        invalidate()
    }

    fun clearSelection() {
        hasCrop = false
        cropRect.setEmpty()
        onCropChanged?.invoke(false)
        invalidate()
    }

    fun getNormalizedCropRect(): RectF? {
        if (!hasCrop || pdfBounds.width() <= 1f || pdfBounds.height() <= 1f) return null
        val clamped = RectF(cropRect)
        if (!clamped.intersect(pdfBounds) || clamped.width() < MIN_CROP_PX || clamped.height() < MIN_CROP_PX) {
            return null
        }
        return RectF(
            ((clamped.left - pdfBounds.left) / pdfBounds.width()).coerceIn(0f, 1f),
            ((clamped.top - pdfBounds.top) / pdfBounds.height()).coerceIn(0f, 1f),
            ((clamped.right - pdfBounds.left) / pdfBounds.width()).coerceIn(0f, 1f),
            ((clamped.bottom - pdfBounds.top) / pdfBounds.height()).coerceIn(0f, 1f),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!hasCrop || cropRect.isEmpty) return

        // Crisp high-contrast double border directly over the clean white E-Ink page
        canvas.drawRect(cropRect, borderPaint)
        canvas.drawRect(cropRect, dashPaint)

        // 4 crisp corner handles
        val r = HANDLE_VISUAL_HALF
        drawHandle(canvas, cropRect.left, cropRect.top, r)
        drawHandle(canvas, cropRect.right, cropRect.top, r)
        drawHandle(canvas, cropRect.left, cropRect.bottom, r)
        drawHandle(canvas, cropRect.right, cropRect.bottom, r)
    }

    private fun drawHandle(canvas: Canvas, cx: Float, cy: Float, half: Float) {
        canvas.drawRect(cx - half, cy - half, cx + half, cy + half, handleFillPaint)
        canvas.drawRect(cx - half, cy - half, cx + half, cy + half, handleStrokePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.coerceIn(pdfBounds.left, pdfBounds.right)
        val y = event.y.coerceIn(pdfBounds.top, pdfBounds.bottom)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = x
                startY = y
                lastX = x
                lastY = y
                dragMode = hitTest(x, y)
                if (dragMode == DragMode.NEW_BOX) {
                    cropRect.set(x, y, x, y)
                    hasCrop = true
                    onCropChanged?.invoke(true)
                }
                runCatching { EpdController.setViewDefaultUpdateMode(this, UpdateMode.DU) }
                invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastX
                val dy = y - lastY
                lastX = x
                lastY = y
                when (dragMode) {
                    DragMode.NEW_BOX -> {
                        cropRect.set(min(startX, x), min(startY, y), max(startX, x), max(startY, y))
                    }
                    DragMode.MOVE -> {
                        val w = cropRect.width()
                        val h = cropRect.height()
                        val nl = (cropRect.left + dx).coerceIn(pdfBounds.left, max(pdfBounds.left, pdfBounds.right - w))
                        val nt = (cropRect.top + dy).coerceIn(pdfBounds.top, max(pdfBounds.top, pdfBounds.bottom - h))
                        cropRect.set(nl, nt, nl + w, nt + h)
                    }
                    DragMode.TL -> {
                        cropRect.left = x.coerceIn(pdfBounds.left, cropRect.right - MIN_CROP_PX)
                        cropRect.top = y.coerceIn(pdfBounds.top, cropRect.bottom - MIN_CROP_PX)
                    }
                    DragMode.TR -> {
                        cropRect.right = x.coerceIn(cropRect.left + MIN_CROP_PX, pdfBounds.right)
                        cropRect.top = y.coerceIn(pdfBounds.top, cropRect.bottom - MIN_CROP_PX)
                    }
                    DragMode.BL -> {
                        cropRect.left = x.coerceIn(pdfBounds.left, cropRect.right - MIN_CROP_PX)
                        cropRect.bottom = y.coerceIn(cropRect.top + MIN_CROP_PX, pdfBounds.bottom)
                    }
                    DragMode.BR -> {
                        cropRect.right = x.coerceIn(cropRect.left + MIN_CROP_PX, pdfBounds.right)
                        cropRect.bottom = y.coerceIn(cropRect.top + MIN_CROP_PX, pdfBounds.bottom)
                    }
                    DragMode.NONE -> Unit
                }
                invalidate()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (abs(cropRect.width()) < MIN_CROP_PX || abs(cropRect.height()) < MIN_CROP_PX) {
                    hasCrop = false
                    cropRect.setEmpty()
                    onCropChanged?.invoke(false)
                }
                dragMode = DragMode.NONE
                runCatching {
                    EpdController.resetViewUpdateMode(this)
                    EpdController.invalidate(this, UpdateMode.GU)
                }
                invalidate()
            }
        }
        return true
    }

    private fun hitTest(x: Float, y: Float): DragMode {
        if (!hasCrop || cropRect.isEmpty) return DragMode.NEW_BOX
        if (hypot(x - cropRect.left, y - cropRect.top) <= HANDLE_HIT_RADIUS) return DragMode.TL
        if (hypot(x - cropRect.right, y - cropRect.top) <= HANDLE_HIT_RADIUS) return DragMode.TR
        if (hypot(x - cropRect.left, y - cropRect.bottom) <= HANDLE_HIT_RADIUS) return DragMode.BL
        if (hypot(x - cropRect.right, y - cropRect.bottom) <= HANDLE_HIT_RADIUS) return DragMode.BR
        if (cropRect.contains(x, y)) return DragMode.MOVE
        return DragMode.NEW_BOX
    }

    companion object {
        private const val MIN_CROP_PX = 36f
        private const val HANDLE_HIT_RADIUS = 56f
        private const val HANDLE_VISUAL_HALF = 12f
    }
}
