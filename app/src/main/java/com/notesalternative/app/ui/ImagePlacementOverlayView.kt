package com.notesalternative.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.notesalternative.app.model.PageImage
import com.notesalternative.app.model.ViewportState
import java.io.File
import kotlin.math.hypot
import kotlin.math.max

/**
 * Interactive overlay shown when inserting or repositioning/resizing images & PDF snips on a page.
 * Supports drag-to-move, proportional bottom-right corner resize, and delete.
 */
class ImagePlacementOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private enum class Action { NONE, MOVE, RESIZE }

    private val items = mutableListOf<PageImage>()
    private val bmpCache = HashMap<String, Bitmap>()
    private var selectedId: String? = null
    private var viewport: ViewportState = ViewportState.IDENTITY

    private var action = Action.NONE
    private var lastPageX = 0f
    private var lastPageY = 0f
    private var aspectRatio = 1f

    var onSelectionChanged: ((PageImage?) -> Unit)? = null

    private val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val selectedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val unselectedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF777777.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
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

    fun startEditing(
        images: List<PageImage>,
        selectImageId: String?,
        currentViewport: ViewportState,
    ) {
        recycleBitmaps()
        items.clear()
        items.addAll(images)
        viewport = currentViewport
        selectedId = selectImageId ?: items.lastOrNull()?.id
        for (img in items) {
            val f = File(img.filePath)
            if (f.exists()) {
                BitmapFactory.decodeFile(f.absolutePath)?.let { bmpCache[img.id] = it }
            }
        }
        visibility = VISIBLE
        onSelectionChanged?.invoke(getSelectedImage())
        invalidate()
    }

    fun finishEditing(): List<PageImage> {
        val result = items.toList()
        visibility = GONE
        recycleBitmaps()
        items.clear()
        selectedId = null
        return result
    }

    fun getSelectedImage(): PageImage? = items.firstOrNull { it.id == selectedId }

    fun deleteSelected(): PageImage? {
        val idx = items.indexOfFirst { it.id == selectedId }
        if (idx < 0) return null
        val removed = items.removeAt(idx)
        bmpCache.remove(removed.id)?.recycle()
        selectedId = items.lastOrNull()?.id
        onSelectionChanged?.invoke(getSelectedImage())
        invalidate()
        return removed
    }

    private fun recycleBitmaps() {
        for (b in bmpCache.values) {
            if (!b.isRecycled) b.recycle()
        }
        bmpCache.clear()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (img in items) {
            val rect = imageScreenRect(img)
            val bmp = bmpCache[img.id]
            if (bmp != null && !bmp.isRecycled) {
                canvas.drawBitmap(bmp, null, rect, imgPaint)
            }
            val isSel = img.id == selectedId
            canvas.drawRect(rect, if (isSel) selectedBorderPaint else unselectedBorderPaint)
            if (isSel) {
                val r = HANDLE_VISUAL_HALF
                canvas.drawRect(rect.right - r, rect.bottom - r, rect.right + r, rect.bottom + r, handleFillPaint)
                canvas.drawRect(rect.right - r, rect.bottom - r, rect.right + r, rect.bottom + r, handleStrokePaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val sx = event.x
        val sy = event.y
        val px = viewport.screenToPageX(sx)
        val py = viewport.screenToPageY(sy)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastPageX = px
                lastPageY = py
                action = Action.NONE

                // Check bottom-right resize handle of selected item first
                val sel = getSelectedImage()
                if (sel != null) {
                    val sr = imageScreenRect(sel)
                    if (hypot(sx - sr.right, sy - sr.bottom) <= HANDLE_HIT_RADIUS) {
                        action = Action.RESIZE
                        aspectRatio = if (sel.height > 1f) sel.width / sel.height else 1f
                        return true
                    }
                }

                // Otherwise select topmost image under pointer
                val hit = items.asReversed().firstOrNull { img ->
                    imageScreenRect(img).contains(sx, sy)
                }
                if (hit != null) {
                    selectedId = hit.id
                    action = Action.MOVE
                    onSelectionChanged?.invoke(hit)
                    invalidate()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = items.indexOfFirst { it.id == selectedId }
                if (idx < 0) return true
                val cur = items[idx]
                val dx = px - lastPageX
                val dy = py - lastPageY
                lastPageX = px
                lastPageY = py

                when (action) {
                    Action.MOVE -> {
                        val maxX = max(0f, width.toFloat() - cur.width * 0.25f)
                        val maxY = max(0f, height.toFloat() - cur.height * 0.25f)
                        items[idx] = cur.copy(
                            x = (cur.x + dx).coerceIn(-cur.width * 0.5f, maxX),
                            y = (cur.y + dy).coerceIn(-cur.height * 0.5f, maxY),
                        )
                        invalidate()
                    }
                    Action.RESIZE -> {
                        val newW = (px - cur.x).coerceIn(MIN_IMAGE_SIZE, width * 1.4f)
                        val newH = (newW / aspectRatio).coerceAtLeast(MIN_IMAGE_SIZE)
                        items[idx] = cur.copy(width = newW, height = newH)
                        invalidate()
                    }
                    Action.NONE -> Unit
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                action = Action.NONE
            }
        }
        return true
    }

    private fun imageScreenRect(img: PageImage): RectF {
        return viewport.pageRectToScreen(RectF(img.x, img.y, img.x + img.width, img.y + img.height))
    }

    companion object {
        private const val HANDLE_HIT_RADIUS = 58f
        private const val HANDLE_VISUAL_HALF = 14f
        private const val MIN_IMAGE_SIZE = 72f
    }
}
