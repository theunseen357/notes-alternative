package com.notesalternative.app.model

import kotlin.math.floor

/**
 * Pure coordinate-mapping & pagination helpers for Continuous A4 Infinite Vertical Scroll mode.
 * Maps seamlessly between unified virtual canvas coordinates and individual A4 SQLite pages.
 */
object ContinuousPageMapper {

    /** Returns the 0-based A4 page index that owns [virtualY]. */
    @JvmStatic
    fun pageIndexForVirtualY(virtualY: Float, a4PageHeightPx: Int, pageCount: Int): Int {
        if (pageCount <= 1 || a4PageHeightPx <= 0) return 0
        val idx = floor((virtualY / a4PageHeightPx.toFloat()).toDouble()).toInt()
        return idx.coerceIn(0, pageCount - 1)
    }

    @JvmStatic
    fun virtualToLocalY(virtualY: Float, pageIndex: Int, a4PageHeightPx: Int): Float {
        return virtualY - pageIndex * a4PageHeightPx.toFloat()
    }

    @JvmStatic
    fun localToVirtualY(localY: Float, pageIndex: Int, a4PageHeightPx: Int): Float {
        return localY + pageIndex * a4PageHeightPx.toFloat()
    }

    /**
     * Returns true when the user has scrolled into the lower 35% of the last A4 page,
     * triggering automatic seamless creation of the next A4 page for true infinite scroll.
     */
    @JvmStatic
    fun shouldAutoAppendNextPage(
        viewportBottomVirtualY: Float,
        a4PageHeightPx: Int,
        pageCount: Int,
    ): Boolean {
        if (a4PageHeightPx <= 0 || pageCount <= 0) return false
        val thresholdY = (pageCount - 0.35f) * a4PageHeightPx.toFloat()
        return viewportBottomVirtualY >= thresholdY
    }

    /**
     * Computes a compact inclusive [startPage, endPage] sliding window around [centerPageIdx]
     * for smooth GPU panning snapshots without allocating huge bitmaps in 100+ page notebooks.
     */
    @JvmStatic
    fun computeSlidingSnapshotWindow(
        centerPageIdx: Int,
        pageCount: Int,
        radiusPages: Int = 1,
    ): IntArray {
        if (pageCount <= 0) return intArrayOf(0, 0)
        val clampedCenter = centerPageIdx.coerceIn(0, pageCount - 1)
        val start = (clampedCenter - radiusPages).coerceAtLeast(0)
        val end = (clampedCenter + radiusPages).coerceAtMost(pageCount - 1)
        return intArrayOf(start, end)
    }
}
