package com.notesalternative.app.model

import kotlin.math.roundToInt

/**
 * Pure JVM-testable geometry math for [com.notesalternative.app.ui.EinkScrollRailView].
 * Computes exact thumb bounds inside a vertical white-bordered scroll track and maps
 * direct touch/drag Y positions along the rail back to ScrollView scrollY offsets.
 */
object EinkScrollRailMath {

    data class ThumbGeometry(
        val top: Float,
        val bottom: Float,
        val progress: Float,
    ) {
        val height: Float
            get() = bottom - top
    }

    /**
     * Returns `null` when content fits cleanly inside the viewport (rail auto-hides),
     * or exact [ThumbGeometry] within `[trackTop, trackBottom]` when scrollable.
     */
    @JvmStatic
    fun computeThumbGeometry(
        trackTop: Float,
        trackBottom: Float,
        viewportHeight: Int,
        contentHeight: Int,
        scrollY: Int,
        minThumbHeight: Float,
    ): ThumbGeometry? {
        if (viewportHeight <= 0 || contentHeight <= viewportHeight + 4) {
            return null
        }
        val trackHeight = trackBottom - trackTop
        if (trackHeight <= 2f) {
            return null
        }
        val maxScroll = (contentHeight - viewportHeight).coerceAtLeast(1)
        val visibleFraction = (viewportHeight.toFloat() / contentHeight.toFloat()).coerceIn(0.05f, 1f)
        val effectiveMin = minThumbHeight.coerceIn(4f, trackHeight)
        val thumbHeight = (trackHeight * visibleFraction).coerceIn(effectiveMin, trackHeight)
        val travel = (trackHeight - thumbHeight).coerceAtLeast(0f)
        val progress = (scrollY.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)
        val top = trackTop + travel * progress
        return ThumbGeometry(
            top = top,
            bottom = (top + thumbHeight).coerceAtMost(trackBottom),
            progress = progress,
        )
    }

    /**
     * Maps a touch Y coordinate along the rail to the corresponding target `scrollY`
     * so users can tap or drag the E-Ink scroll rail directly.
     */
    @JvmStatic
    fun touchYToScrollY(
        touchY: Float,
        trackTop: Float,
        trackBottom: Float,
        thumbHeight: Float,
        viewportHeight: Int,
        contentHeight: Int,
    ): Int {
        val maxScroll = (contentHeight - viewportHeight).coerceAtLeast(0)
        if (maxScroll == 0) return 0
        val trackHeight = trackBottom - trackTop
        val travel = (trackHeight - thumbHeight).coerceAtLeast(1f)
        val clampedThumbTop = (touchY - thumbHeight * 0.5f).coerceIn(trackTop, trackTop + travel)
        val fraction = ((clampedThumbTop - trackTop) / travel).coerceIn(0f, 1f)
        return (fraction * maxScroll).roundToInt().coerceIn(0, maxScroll)
    }
}
