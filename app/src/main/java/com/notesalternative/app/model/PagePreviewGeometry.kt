package com.notesalternative.app.model

import kotlin.math.roundToInt

/**
 * Pure JVM-testable canvas & thumbnail dimension alignment math ensuring Page Preview grids
 * and handwriting align 1:1 with the live editor canvas across all grid templates, column
 * densities, and device screen sizes (including legacy pre-Side-Rail 1860px pages).
 */
object PagePreviewGeometry {

    const val DEFAULT_A4_WIDTH_PX: Int = 1754
    const val DEFAULT_A4_HEIGHT_PX: Int = 2480
    const val ISO_A4_HEIGHT_TO_WIDTH_RATIO: Float = DEFAULT_A4_HEIGHT_PX.toFloat() / DEFAULT_A4_WIDTH_PX.toFloat()
    const val BASE_THUMB_WIDTH_PX: Int = 540
    const val SEARCH_PREVIEW_WIDTH_PX: Int = 860

    /**
     * Computes exact ISO A4 portrait height for a given container width so Library cover previews
     * display 100% of Page 1 from top edge to bottom edge with zero cropping.
     */
    @JvmStatic
    fun computeA4HeightPx(widthPx: Int): Int {
        if (widthPx <= 0) return 0
        return (widthPx.toFloat() * ISO_A4_HEIGHT_TO_WIDTH_RATIO).roundToInt().coerceAtLeast(1)
    }

    /**
     * Resolves the exact logical page dimensions to persist when saving a page from the editor.
     * Uses the live canvas dimensions rather than `maxOf(oldPageW, canvasW)` so legacy 1860px or
     * rotated-landscape page records immediately normalize to the active A4 editor sheet.
     */
    @JvmStatic
    fun resolveSaveDimensions(
        canvasWidthPx: Int,
        canvasHeightPx: Int,
        logicalPageHeightPx: Int,
        existingPageWidthPx: Int,
        existingPageHeightPx: Int,
    ): Pair<Int, Int> {
        val w = if (canvasWidthPx > 0) canvasWidthPx else existingPageWidthPx
        val activeH = if (logicalPageHeightPx > 0) logicalPageHeightPx else canvasHeightPx
        val h = if (activeH > 0) activeH else existingPageHeightPx
        return w to h
    }

    /**
     * Resolves the exact page-space `(widthPx, heightPx)` that [TemplateRenderer] and stroke
     * scaling must use when rendering a page thumbnail so every grid line aligns 1:1 with the ink
     * drawn on the live editor canvas:
     *  1. If opened from the live editor (`editorOverrideW/H > 0`), ALWAYS use the live editor's
     *     exact canvas dimensions (matching `PenManager.drawPaneBackgroundAndImages` 1:1).
     *  2. Otherwise (Library cover preview), if the page record is missing dimensions or stuck on
     *     a stale pre-Side-Rail portrait width (e.g. `1860x2480` on a `1754x2480` device), align
     *     to the device's measured portrait editor canvas.
     *  3. Otherwise use the page's saved dimensions, falling back to ISO A4 `1754x2480`.
     */
    @JvmStatic
    fun resolveEffectivePageDimensions(
        pageWidthPx: Int,
        pageHeightPx: Int,
        editorOverrideW: Int = 0,
        editorOverrideH: Int = 0,
        deviceMeasuredW: Int = 0,
        deviceMeasuredH: Int = 0,
    ): Pair<Int, Int> {
        if (editorOverrideW > 0 && editorOverrideH > 0) {
            return editorOverrideW to editorOverrideH
        }
        if (deviceMeasuredW > 0 && deviceMeasuredH > 0) {
            val missing = pageWidthPx <= 0 || pageHeightPx <= 0
            val stalePreRailPortrait = pageWidthPx > deviceMeasuredW &&
                pageHeightPx == deviceMeasuredH &&
                pageHeightPx > pageWidthPx
            if (missing || stalePreRailPortrait) {
                return deviceMeasuredW to deviceMeasuredH
            }
        }
        val w = if (pageWidthPx > 0) pageWidthPx else DEFAULT_A4_WIDTH_PX
        val h = if (pageHeightPx > 0) pageHeightPx else DEFAULT_A4_HEIGHT_PX
        return w to h
    }

    /**
     * Computes exact aspect-preserving thumbnail bitmap dimensions for a given `(pageW, pageH)`
     * so `scaleX == scaleY` (grid squares stay exact squares with zero directional stretch).
     * For ISO A4 `1754x2480` at `baseWidth = 540`, produces exact `540x764`.
     */
    @JvmStatic
    fun computeThumbnailPixelSize(
        pageWidthPx: Int,
        pageHeightPx: Int,
        baseWidthPx: Int = BASE_THUMB_WIDTH_PX,
    ): Pair<Int, Int> {
        val safeW = if (pageWidthPx > 0) pageWidthPx else DEFAULT_A4_WIDTH_PX
        val safeH = if (pageHeightPx > 0) pageHeightPx else DEFAULT_A4_HEIGHT_PX
        val thumbW = baseWidthPx.coerceAtLeast(120)
        val maxThumbH = maxOf(960, (thumbW * 1.85f).roundToInt())
        val thumbH = ((thumbW.toFloat() * safeH.toFloat()) / safeW.toFloat())
            .roundToInt()
            .coerceIn(280, maxThumbH)
        return thumbW to thumbH
    }

    /**
     * Computes high-contrast E-Ink thumbnail stroke width in compact thumbnail pixels (`540x764` space).
     * Regular ink gets a crisp floor (`>= 2.35 px`) and gentle boost so thin 0.30–0.50 mm pens
     * retain solid pitch-black (`#000000`) core pixels even after 4-column / Compact Grid downscaling
     * instead of bilinear-averaging into washed-out gray.
     */
    @JvmStatic
    fun computeThumbnailStrokeWidthPx(
        strokeWidthMm: Float,
        scaleX: Float,
        isMarker: Boolean,
    ): Float {
        val rawWidthPx = (strokeWidthMm * 11.8f) * scaleX
        return if (isMarker) {
            maxOf(6.5f, rawWidthPx)
        } else {
            maxOf(2.35f, (rawWidthPx * 1.45f).coerceAtMost(11f))
        }
    }

    /**
     * Computes true-to-life proportional stroke width for large 2-column Search Result previews
     * (`860x1216` native resolution — ~1:1 screen pixels on a 1860px-wide Boox Go 10.3), avoiding
     * the thick/bloated stroke look caused by upscaling boosted 4-column thumbnails.
     */
    @JvmStatic
    fun computeSearchPreviewStrokeWidthPx(
        strokeWidthMm: Float,
        scaleX: Float,
        isMarker: Boolean,
    ): Float {
        val rawWidthPx = (strokeWidthMm * 11.8f) * scaleX
        return if (isMarker) {
            maxOf(8.0f, rawWidthPx)
        } else {
            maxOf(1.25f, (rawWidthPx * 1.05f).coerceAtMost(16f))
        }
    }
}
