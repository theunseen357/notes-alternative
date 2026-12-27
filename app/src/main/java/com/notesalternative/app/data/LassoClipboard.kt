package com.notesalternative.app.data

import android.content.Context
import android.graphics.RectF
import com.notesalternative.app.model.PageImage
import com.notesalternative.app.pen.shape.Shape
import com.notesalternative.app.pen.util.ShapeUtils
import java.io.File
import java.util.UUID

/**
 * Process-wide Clipboard for Lasso Copy / Paste across pages and notebooks.
 * Stores deep-cloned Onyx Shapes and copied image PNGs relative to the original selection center.
 */
object LassoClipboard {

    data class CopiedImage(
        val tempFilePath: String,
        val relX: Float,
        val relY: Float,
        val width: Float,
        val height: Float,
    )

    private var copiedShapes: List<Shape> = emptyList()
    private var copiedImages: List<CopiedImage> = emptyList()
    private var originCenterX: Float = 0f
    private var originCenterY: Float = 0f

    @Synchronized
    fun hasContent(): Boolean = copiedShapes.isNotEmpty() || copiedImages.isNotEmpty()

    @Synchronized
    fun getShapesSnapshot(): List<Shape> = copiedShapes.map { ShapeUtils.cloneShape(it, it.touchPointList) }

    @Synchronized
    fun getImagesSnapshot(): List<CopiedImage> = copiedImages.filter { File(it.tempFilePath).exists() }

    @Synchronized
    fun getOriginCenter(): Pair<Float, Float> = originCenterX to originCenterY

    @Synchronized
    fun copySelection(
        context: Context,
        shapes: List<Shape>,
        images: List<PageImage>,
        selectionBounds: RectF,
    ) {
        val clipDir = File(context.cacheDir, "lasso_clipboard").apply { mkdirs() }
        // Clean previous clipboard temp images
        clipDir.listFiles()?.forEach { runCatching { it.delete() } }

        val cx = if (!selectionBounds.isEmpty) selectionBounds.centerX() else 0f
        val cy = if (!selectionBounds.isEmpty) selectionBounds.centerY() else 0f
        originCenterX = cx
        originCenterY = cy

        copiedShapes = shapes.map { ShapeUtils.cloneShape(it, it.touchPointList) }

        val imgOut = mutableListOf<CopiedImage>()
        for (img in images) {
            val src = File(img.filePath)
            if (!src.exists()) continue
            val tempCopy = File(clipDir, "clip_${UUID.randomUUID()}.png")
            runCatching { src.copyTo(tempCopy, overwrite = true) }
            if (tempCopy.exists()) {
                imgOut += CopiedImage(
                    tempFilePath = tempCopy.absolutePath,
                    relX = img.x - cx,
                    relY = img.y - cy,
                    width = img.width,
                    height = img.height,
                )
            }
        }
        copiedImages = imgOut
    }

    @Synchronized
    fun summary(): String {
        val s = copiedShapes.size
        val i = copiedImages.size
        return when {
            s > 0 && i > 0 -> "$s stroke(s), $i image(s)"
            s > 0 -> "$s stroke${if (s == 1) "" else "s"}"
            i > 0 -> "$i image${if (i == 1) "" else "s"}"
            else -> ""
        }
    }

    @Synchronized
    fun clear() {
        copiedShapes = emptyList()
        copiedImages = emptyList()
    }
}
