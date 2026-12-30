package com.notesalternative.app.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure JVM-testable dirty-rectangle diff math used by [com.notesalternative.app.pen.PenManager]
 * so Lasso moves/resizes/restyles/deletes and Undo/Redo redraw ONLY the changed page region
 * instead of re-rasterizing every stroke and image on the page.
 */
object DirtyRegionMath {

    data class BoundsBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)

        fun inset(dx: Float, dy: Float): BoundsBox = BoundsBox(
            left = left + dx,
            top = top + dy,
            right = right - dx,
            bottom = bottom - dy,
        )
    }

    data class ImageDiffResult(
        val dirtyBounds: BoundsBox?,
        val imagesChanged: Boolean,
        val bitmapCacheInvalidated: Boolean,
    )

    @JvmStatic
    fun unionBounds(a: BoundsBox?, b: BoundsBox?): BoundsBox? {
        if (a == null) return b
        if (b == null) return a
        return BoundsBox(
            left = min(a.left, b.left),
            top = min(a.top, b.top),
            right = max(a.right, b.right),
            bottom = max(a.bottom, b.bottom),
        )
    }

    @JvmStatic
    fun computeImageListDiff(
        before: List<PageImage>,
        after: List<PageImage>,
    ): ImageDiffResult {
        val beforeById = HashMap<String, PageImage>(before.size)
        for (img in before) {
            beforeById[img.id] = img
        }
        val afterById = HashMap<String, PageImage>(after.size)
        for (img in after) {
            afterById[img.id] = img
        }

        var dirty: BoundsBox? = null
        var changed = before.size != after.size
        var cacheInvalidated = false

        fun imgBox(img: PageImage): BoundsBox = BoundsBox(
            left = img.x,
            top = img.y,
            right = img.x + img.width,
            bottom = img.y + img.height,
        )

        for (oldImg in before) {
            val newImg = afterById[oldImg.id]
            if (newImg == null) {
                dirty = unionBounds(dirty, imgBox(oldImg))
                changed = true
                cacheInvalidated = true
            } else {
                val geomChanged = abs(oldImg.x - newImg.x) > 0.5f ||
                    abs(oldImg.y - newImg.y) > 0.5f ||
                    abs(oldImg.width - newImg.width) > 0.5f ||
                    abs(oldImg.height - newImg.height) > 0.5f ||
                    oldImg.zOrder != newImg.zOrder
                val fileChanged = oldImg.filePath != newImg.filePath
                if (geomChanged || fileChanged) {
                    dirty = unionBounds(dirty, imgBox(oldImg))
                    dirty = unionBounds(dirty, imgBox(newImg))
                    changed = true
                }
                if (fileChanged) {
                    cacheInvalidated = true
                }
            }
        }

        for (newImg in after) {
            if (!beforeById.containsKey(newImg.id)) {
                dirty = unionBounds(dirty, imgBox(newImg))
                changed = true
                cacheInvalidated = true
            }
        }

        return ImageDiffResult(
            dirtyBounds = dirty?.inset(-16f, -16f),
            imagesChanged = changed,
            bitmapCacheInvalidated = cacheInvalidated,
        )
    }

    @JvmStatic
    fun shouldUseDirtyRegionRedraw(
        dirtyScreenW: Float,
        dirtyScreenH: Float,
        viewportW: Int,
        viewportH: Int,
    ): Boolean {
        if (viewportW <= 0 || viewportH <= 0) return false
        if (dirtyScreenW <= 0f || dirtyScreenH <= 0f) return false
        val dirtyArea = dirtyScreenW * dirtyScreenH
        val totalArea = viewportW.toFloat() * viewportH.toFloat()
        return dirtyArea <= totalArea * 0.55f
    }
}
