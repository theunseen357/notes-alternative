package com.notesalternative.app.model

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure JVM-testable geometry for resizable Top/Bottom Split Screen where:
 *  - Top control bar sits at `[0, topBarHeightPx)`.
 *  - Top pane canvas sits at `[topBarHeightPx, dividerY)`.
 *  - Bottom control / drag bar sits at `[dividerY, dividerY + bottomBarHeightPx)`.
 *  - Bottom pane canvas sits at `[dividerY + bottomBarHeightPx, canvasHeightPx)`.
 */
object SplitScreenGeometry {

    const val DEFAULT_RATIO = 0.50f
    const val MIN_RATIO = 0.18f
    const val MAX_RATIO = 0.82f
    const val CENTER_SNAP_TOLERANCE = 0.025f
    const val DEFAULT_MIN_PANE_HEIGHT_PX = 220

    @JvmStatic
    fun clampRatio(ratio: Float): Float {
        if (!ratio.isFinite()) return DEFAULT_RATIO
        return ratio.coerceIn(MIN_RATIO, MAX_RATIO)
    }

    @JvmStatic
    fun snapRatioToCenter(ratio: Float, tolerance: Float = CENTER_SNAP_TOLERANCE): Float {
        val clamped = clampRatio(ratio)
        return if (abs(clamped - DEFAULT_RATIO) <= tolerance) DEFAULT_RATIO else clamped
    }

    @JvmStatic
    fun computeDividerY(
        canvasHeightPx: Int,
        topBarHeightPx: Int,
        bottomBarHeightPx: Int,
        ratio: Float,
        minPaneHeightPx: Int = DEFAULT_MIN_PANE_HEIGHT_PX,
    ): Int {
        if (canvasHeightPx <= 0) return 0
        val topH = topBarHeightPx.coerceAtLeast(0)
        val botH = bottomBarHeightPx.coerceAtLeast(0)
        val usableH = (canvasHeightPx - topH - botH).coerceAtLeast(0)
        if (usableH == 0) return topH.coerceAtMost(canvasHeightPx)

        val safeMinPane = minPaneHeightPx.coerceAtLeast(0).coerceAtMost(usableH / 2)
        val minY = topH + safeMinPane
        val maxY = (canvasHeightPx - botH - safeMinPane).coerceAtLeast(minY)
        val clampedRatio = clampRatio(ratio)
        val rawY = topH + (usableH * clampedRatio).roundToInt()
        return rawY.coerceIn(minY, maxY)
    }

    @JvmStatic
    fun computeRatioFromDividerY(
        dividerY: Int,
        canvasHeightPx: Int,
        topBarHeightPx: Int,
        bottomBarHeightPx: Int,
        snapCenter: Boolean = true,
        minPaneHeightPx: Int = DEFAULT_MIN_PANE_HEIGHT_PX,
    ): Float {
        if (canvasHeightPx <= 0) return DEFAULT_RATIO
        val topH = topBarHeightPx.coerceAtLeast(0)
        val botH = bottomBarHeightPx.coerceAtLeast(0)
        val usableH = (canvasHeightPx - topH - botH).coerceAtLeast(1)
        val safeMinPane = minPaneHeightPx.coerceAtLeast(0).coerceAtMost(usableH / 2)
        val minY = topH + safeMinPane
        val maxY = (canvasHeightPx - botH - safeMinPane).coerceAtLeast(minY)
        val clampedY = dividerY.coerceIn(minY, maxY)
        val rawRatio = (clampedY - topH).toFloat() / usableH.toFloat()
        return if (snapCenter) snapRatioToCenter(rawRatio) else clampRatio(rawRatio)
    }

    @JvmStatic
    fun formatRatioLabel(ratio: Float): String {
        val topPct = (clampRatio(ratio) * 100f).roundToInt().coerceIn(1, 99)
        val botPct = 100 - topPct
        return "$topPct% / $botPct%"
    }

    /**
     * Picks the most useful complementary page when splitting the SAME notebook into Top + Bottom
     * panes: if the user is on Page 1 (`0`), opens Page 2 (`1`) on top; if the user is working on
     * any later page (`>= 1`), opens Page 1 (`0`, typically formula sheet / problem statement) on top.
     */
    @JvmStatic
    fun pickComplementaryPageIndex(currentPageIdx: Int, pageCount: Int): Int {
        if (pageCount <= 1) return 0
        val clampedCur = currentPageIdx.coerceIn(0, pageCount - 1)
        return if (clampedCur == 0) 1 else 0
    }

    /**
     * Keeps the top split pane pointing at the exact same underlying page after a new page is
     * inserted into the same notebook at [insertedAtIdx].
     */
    @JvmStatic
    fun adjustSplitIndexAfterInsert(splitPageIdx: Int, insertedAtIdx: Int, newPageCount: Int): Int {
        if (newPageCount <= 0) return 0
        val shifted = if (insertedAtIdx <= splitPageIdx) splitPageIdx + 1 else splitPageIdx
        return shifted.coerceIn(0, newPageCount - 1)
    }

    /**
     * Keeps the top split pane index valid after a page at [deletedIdx] is removed from the same notebook.
     */
    @JvmStatic
    fun adjustSplitIndexAfterDelete(splitPageIdx: Int, deletedIdx: Int, newPageCount: Int): Int {
        if (newPageCount <= 0) return 0
        val shifted = if (deletedIdx < splitPageIdx) splitPageIdx - 1 else splitPageIdx
        return shifted.coerceIn(0, newPageCount - 1)
    }

    /**
     * Formats the top or bottom split pane title so same-notebook splits clearly distinguish both panes.
     */
    @JvmStatic
    fun formatPaneTitle(title: String, sameNotebookSplit: Boolean, isTopPane: Boolean): String {
        val clean = title.ifBlank { "Untitled" }
        if (!sameNotebookSplit) return clean
        return if (isTopPane) "$clean  \u2022  Top" else "$clean  \u2022  Bottom"
    }
}
