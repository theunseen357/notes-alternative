package com.notesalternative.app.model

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure physical-pixel layout geometry for Option 4 (Vertical Side Rail + Exact ISO 216 A4 Page).
 *
 * On Onyx Boox Go 10.3 (1860 x 2480 physical px at 300 PPI):
 *  - Exact ISO A4 width for 2480 px height = round(2480 / sqrt(2)) = 1754 px
 *  - Dedicated Side Rail width = 1860 - 1754 = 106 px (~9.0 mm physical)
 *  - Resulting sheet is 1754 x 2480 px (aspect ratio 1.4139:1, within 0.02% of ISO 216 A4)
 *
 * Because this width is calculated strictly from physical display pixels (independent of the user's
 * UI Scale setting or Zen Fullscreen toggle), changing UI Scale or toggling Zen NEVER resizes,
 * crops, or shifts the notebook page or grid!
 */
object A4RailGeometry {

    const val ISO_A4_RATIO: Double = 1.4142135623730951
    const val MIN_PORTRAIT_RAIL_PX: Int = 84
    const val MAX_PORTRAIT_RAIL_PX: Int = 152
    const val MIN_LANDSCAPE_RAIL_PX: Int = 88
    const val MAX_LANDSCAPE_RAIL_PX: Int = 132

    data class RailLayoutMetrics(
        val railWidthPx: Int,
        val pageWidthPx: Int,
        val pageHeightPx: Int,
    ) {
        val pageAspectRatio: Double
            get() = if (pageWidthPx > 0) pageHeightPx.toDouble() / pageWidthPx.toDouble() else sqrt(2.0)
    }

    @JvmStatic
    fun computeMetrics(physicalScreenWidthPx: Int, physicalScreenHeightPx: Int): RailLayoutMetrics {
        if (physicalScreenWidthPx <= 0 || physicalScreenHeightPx <= 0) {
            return RailLayoutMetrics(railWidthPx = 106, pageWidthPx = 1754, pageHeightPx = 2480)
        }
        val isPortrait = physicalScreenHeightPx > physicalScreenWidthPx
        val railW = if (isPortrait) {
            val exactA4Width = (physicalScreenHeightPx.toDouble() / ISO_A4_RATIO).roundToInt()
            val rawRail = physicalScreenWidthPx - exactA4Width
            rawRail.coerceIn(MIN_PORTRAIT_RAIL_PX, MAX_PORTRAIT_RAIL_PX)
        } else {
            (physicalScreenWidthPx * 0.052f).roundToInt()
                .coerceIn(MIN_LANDSCAPE_RAIL_PX, MAX_LANDSCAPE_RAIL_PX)
        }
        val clampedRail = railW.coerceAtMost((physicalScreenWidthPx * 0.25f).roundToInt().coerceAtLeast(1))
        val pageW = (physicalScreenWidthPx - clampedRail).coerceAtLeast(1)
        return RailLayoutMetrics(
            railWidthPx = clampedRail,
            pageWidthPx = pageW,
            pageHeightPx = physicalScreenHeightPx,
        )
    }
}
