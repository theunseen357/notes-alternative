package com.notesalternative.app.model

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Pure JVM-testable vector table generator for 300 PPI E-Ink notebooks.
 *
 * Produces clean horizontal & vertical line polylines (plus an optional double header-divider line)
 * snapped cleanly to the active paper grid / ruled lines when [TableSpec.snapToGrid] is enabled,
 * centered inside the currently visible page viewport.
 */
object QuickTableGenerator {

    const val MIN_ROWS = 1
    const val MAX_ROWS = 12
    const val MIN_COLS = 1
    const val MAX_COLS = 10

    private const val SEGMENT_SAMPLE_STEP_PX = 24f
    private const val MIN_CELL_WIDTH_PX = 64f
    private const val MIN_CELL_HEIGHT_PX = 52f

    data class TableSpec(
        val rows: Int = 3,
        val cols: Int = 3,
        val headerRow: Boolean = true,
        val snapToGrid: Boolean = true,
    ) {
        fun normalized(): TableSpec = copy(
            rows = rows.coerceIn(MIN_ROWS, MAX_ROWS),
            cols = cols.coerceIn(MIN_COLS, MAX_COLS),
        )
    }

    data class TablePreset(
        val label: String,
        val rows: Int,
        val cols: Int,
        val headerRow: Boolean,
    )

    val PRESETS: List<TablePreset> = listOf(
        TablePreset("2\u00D72", 2, 2, headerRow = true),
        TablePreset("3\u00D73", 3, 3, headerRow = true),
        TablePreset("4\u00D74", 4, 4, headerRow = true),
        TablePreset("5\u00D73 Truth", 5, 3, headerRow = true),
        TablePreset("4\u00D74 K-Map", 4, 4, headerRow = false),
    )

    data class TableGeometry(
        val strokes: List<List<AutoShapeRecognizer.Pt>>,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val rowYs: List<Float>,
        val colXs: List<Float>,
        val hasHeaderDoubleRule: Boolean,
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val strokeCount: Int get() = strokes.size
    }

    @JvmStatic
    fun expectedStrokeCount(rows: Int, cols: Int, headerRow: Boolean): Int {
        val r = rows.coerceIn(MIN_ROWS, MAX_ROWS)
        val c = cols.coerceIn(MIN_COLS, MAX_COLS)
        val headerExtra = if (headerRow && r >= 2) 1 else 0
        return (r + 1) + (c + 1) + headerExtra
    }

    /**
     * Generates crisp vector strokes for a [rawSpec] table positioned inside the visible page-space
     * rectangle `[visibleLeft, visibleTop, visibleLeft + visibleWidth, visibleTop + visibleHeight]`.
     */
    @JvmStatic
    fun generateTable(
        rawSpec: TableSpec,
        visibleLeft: Float,
        visibleTop: Float,
        visibleWidth: Float,
        visibleHeight: Float,
        gridSnap: AutoShapeRecognizer.GridSnapSpec? = null,
    ): TableGeometry {
        val spec = rawSpec.normalized()
        val visW = visibleWidth.coerceAtLeast(320f)
        val visH = visibleHeight.coerceAtLeast(240f)
        val centerX = visibleLeft + visW * 0.5f
        val centerY = visibleTop + visH * 0.5f

        val maxBoxW = max(240f, visW * 0.78f)
        val maxBoxH = max(180f, visH * 0.64f)

        val useGridX = spec.snapToGrid && gridSnap != null && gridSnap.stepX > 4f
        val useGridY = spec.snapToGrid && gridSnap != null && gridSnap.stepY > 4f

        val cellW: Float
        val left: Float
        if (useGridX && gridSnap != null) {
            val stepX = gridSnap.stepX
            val desiredTotalW = max(visW * 0.64f, spec.cols * max(MIN_CELL_WIDTH_PX, stepX * 2f))
                .coerceAtMost(maxBoxW)
            val maxSquaresPerCol = floor((maxBoxW / (spec.cols * stepX)).toDouble()).toInt().coerceAtLeast(1)
            val desiredSquaresPerCol = round((desiredTotalW / (spec.cols * stepX)).toDouble()).toInt()
                .coerceIn(1, maxSquaresPerCol)
            cellW = desiredSquaresPerCol * stepX
            val totalW = cellW * spec.cols
            val snappedLeft = gridSnap.snapX(centerX - totalW * 0.5f)
            val maxAllowedLeft = (gridSnap.maxX - totalW).coerceAtLeast(gridSnap.minX)
            left = snappedLeft.coerceIn(gridSnap.minX, maxAllowedLeft)
        } else {
            val targetTotalW = (spec.cols * 210f).coerceIn(visW * 0.44f, maxBoxW)
            cellW = max(MIN_CELL_WIDTH_PX, targetTotalW / spec.cols)
            val totalW = cellW * spec.cols
            left = centerX - totalW * 0.5f
        }

        val cellH: Float
        val top: Float
        if (useGridY && gridSnap != null) {
            val stepY = gridSnap.stepY
            val maxSquaresPerRow = floor((maxBoxH / (spec.rows * stepY)).toDouble()).toInt().coerceAtLeast(1)
            val targetCellH = max(MIN_CELL_HEIGHT_PX, min(124f, maxBoxH / spec.rows))
            val desiredSquaresPerRow = round((targetCellH / stepY).toDouble()).toInt()
                .coerceIn(1, maxSquaresPerRow)
            cellH = desiredSquaresPerRow * stepY
            val totalH = cellH * spec.rows
            val snappedTop = gridSnap.snapY(centerY - totalH * 0.5f)
            val clampedTop = if (gridSnap.repeatPageHeight > 0f) {
                snappedTop
            } else {
                val maxAllowedTop = (gridSnap.maxY - totalH).coerceAtLeast(gridSnap.minY)
                snappedTop.coerceIn(gridSnap.minY, maxAllowedTop)
            }
            top = clampedTop
        } else {
            val rawCellH = (maxBoxH / spec.rows).coerceIn(MIN_CELL_HEIGHT_PX, 118f)
            cellH = rawCellH
            val totalH = cellH * spec.rows
            top = centerY - totalH * 0.5f
        }

        val colXs = List(spec.cols + 1) { c -> left + c * cellW }
        val rowYs = List(spec.rows + 1) { r -> top + r * cellH }
        val right = colXs.last()
        val bottom = rowYs.last()

        val strokes = ArrayList<List<AutoShapeRecognizer.Pt>>(
            expectedStrokeCount(spec.rows, spec.cols, spec.headerRow),
        )

        // Horizontal grid lines (top border -> inner row dividers -> bottom border)
        for (y in rowYs) {
            strokes += sampleStraightSegment(left, y, right, y)
        }

        // Crisp double header-divider stroke below row 0 when enabled on multi-row tables
        val hasHeaderDouble = spec.headerRow && spec.rows >= 2
        if (hasHeaderDouble) {
            val offset = min(8.5f, cellH * 0.13f).coerceAtLeast(4.5f)
            val accentY = rowYs[1] + offset
            strokes += sampleStraightSegment(left, accentY, right, accentY)
        }

        // Vertical grid lines (left border -> inner column dividers -> right border)
        for (x in colXs) {
            strokes += sampleStraightSegment(x, top, x, bottom)
        }

        return TableGeometry(
            strokes = strokes,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            rowYs = rowYs,
            colXs = colXs,
            hasHeaderDoubleRule = hasHeaderDouble,
        )
    }

    private fun sampleStraightSegment(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
    ): List<AutoShapeRecognizer.Pt> {
        val len = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()
        val steps = max(2, (len / SEGMENT_SAMPLE_STEP_PX).toInt())
        val pts = ArrayList<AutoShapeRecognizer.Pt>(steps + 1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            pts += AutoShapeRecognizer.Pt(
                x0 + (x1 - x0) * t,
                y0 + (y1 - y0) * t,
            )
        }
        return pts
    }
}
