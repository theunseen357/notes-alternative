package com.notesalternative.app.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * Pure screen-space geometry calculator for rendering zoomed PDF pages directly from vector
 * PDF instructions at native 300 PPI * zoomScale resolution (zero bitmap upscaling blur and
 * constant bounded memory <= screen size).
 *
 * Coordinate pipeline:
 *   PDF point (u, v) in [0..pdfW, 0..pdfH]
 *     -> Logical page pixel:
 *          x_page = u * fitScale + fitDx
 *          y_page = v * fitScale + fitDy
 *     -> Screen / canvas pixel:
 *          x_scr = vpOffsetX + vpScale * x_page
 *          y_scr = paneTop + vpOffsetY + vpScale * (pageOriginY + y_page)
 *     -> Tile bitmap pixel (tile origin at [tileLeft, tileTop]):
 *          x_tile = u * totalScale + matrixTranslateX
 *          y_tile = v * totalScale + matrixTranslateY
 */
object PdfZoomTileGeometry {

    data class TileSpec(
        val tileLeft: Int,
        val tileTop: Int,
        val tileWidth: Int,
        val tileHeight: Int,
        val totalScale: Float,
        val matrixTranslateX: Float,
        val matrixTranslateY: Float,
    ) {
        val tileRight: Int get() = tileLeft + tileWidth
        val tileBottom: Int get() = tileTop + tileHeight
    }

    data class TransformSignature(
        val pdfPath: String,
        val pageIndex: Int,
        val pageWidthPx: Int,
        val pageHeightPx: Int,
        val vpScale: Float,
        val vpOffsetX: Float,
        val vpOffsetY: Float,
        val paneTopPx: Int,
        val pageOriginYPx: Float,
    ) {
        fun matches(other: TransformSignature): Boolean {
            return pdfPath == other.pdfPath &&
                pageIndex == other.pageIndex &&
                pageWidthPx == other.pageWidthPx &&
                pageHeightPx == other.pageHeightPx &&
                paneTopPx == other.paneTopPx &&
                abs(vpScale - other.vpScale) < 0.0005f &&
                abs(vpOffsetX - other.vpOffsetX) < 0.25f &&
                abs(vpOffsetY - other.vpOffsetY) < 0.25f &&
                abs(pageOriginYPx - other.pageOriginYPx) < 0.25f
        }
    }

    data class SubRectCrop(
        val srcLeft: Int,
        val srcTop: Int,
        val srcRight: Int,
        val srcBottom: Int,
    )

    fun computeTile(
        pdfWidthPt: Float,
        pdfHeightPt: Float,
        pageWidthPx: Int,
        pageHeightPx: Int,
        vpScale: Float,
        vpOffsetX: Float,
        vpOffsetY: Float,
        paneLeftPx: Int,
        paneTopPx: Int,
        paneRightPx: Int,
        paneBottomPx: Int,
        pageOriginYPx: Float = 0f,
        clipLeftPx: Int = paneLeftPx,
        clipTopPx: Int = paneTopPx,
        clipRightPx: Int = paneRightPx,
        clipBottomPx: Int = paneBottomPx,
    ): TileSpec? {
        if (pdfWidthPt <= 0f || pdfHeightPt <= 0f || pageWidthPx <= 0 || pageHeightPx <= 0 || vpScale <= 0f) {
            return null
        }
        val fitScale = min(pageWidthPx.toFloat() / pdfWidthPt, pageHeightPx.toFloat() / pdfHeightPt)
        val fitDrawW = pdfWidthPt * fitScale
        val fitDrawH = pdfHeightPt * fitScale
        val fitDx = (pageWidthPx.toFloat() - fitDrawW) * 0.5f
        val fitDy = (pageHeightPx.toFloat() - fitDrawH) * 0.5f

        val totalScale = fitScale * vpScale
        val contentLeft = vpOffsetX + vpScale * fitDx
        val contentTop = paneTopPx.toFloat() + vpOffsetY + vpScale * (pageOriginYPx + fitDy)
        val contentRight = contentLeft + pdfWidthPt * totalScale
        val contentBottom = contentTop + pdfHeightPt * totalScale

        val pageScreenLeft = vpOffsetX
        val pageScreenTop = paneTopPx.toFloat() + vpOffsetY + vpScale * pageOriginYPx
        val pageScreenRight = pageScreenLeft + vpScale * pageWidthPx.toFloat()
        val pageScreenBottom = pageScreenTop + vpScale * pageHeightPx.toFloat()

        val tileLeft = maxOf(
            paneLeftPx,
            clipLeftPx,
            floor(contentLeft).toInt(),
            floor(pageScreenLeft).toInt(),
        )
        val tileTop = maxOf(
            paneTopPx,
            clipTopPx,
            floor(contentTop).toInt(),
            floor(pageScreenTop).toInt(),
        )
        val tileRight = minOf(
            paneRightPx,
            clipRightPx,
            ceil(contentRight).toInt(),
            ceil(pageScreenRight).toInt(),
        )
        val tileBottom = minOf(
            paneBottomPx,
            clipBottomPx,
            ceil(contentBottom).toInt(),
            ceil(pageScreenBottom).toInt(),
        )

        val tileW = tileRight - tileLeft
        val tileH = tileBottom - tileTop
        if (tileW <= 0 || tileH <= 0) {
            return null
        }

        return TileSpec(
            tileLeft = tileLeft,
            tileTop = tileTop,
            tileWidth = tileW,
            tileHeight = tileH,
            totalScale = totalScale,
            matrixTranslateX = contentLeft - tileLeft.toFloat(),
            matrixTranslateY = contentTop - tileTop.toFloat(),
        )
    }

    /**
     * If [cachedTile] was rendered for the exact same viewport transform and fully encloses [requested],
     * returns the pixel sub-rectangle inside [cachedTile]'s bitmap to blit directly with zero PDF re-parse.
     */
    fun computeCachedSubRect(cachedTile: TileSpec, requested: TileSpec): SubRectCrop? {
        if (requested.tileLeft < cachedTile.tileLeft ||
            requested.tileTop < cachedTile.tileTop ||
            requested.tileRight > cachedTile.tileRight ||
            requested.tileBottom > cachedTile.tileBottom
        ) {
            return null
        }
        val sl = requested.tileLeft - cachedTile.tileLeft
        val st = requested.tileTop - cachedTile.tileTop
        return SubRectCrop(
            srcLeft = sl,
            srcTop = st,
            srcRight = sl + requested.tileWidth,
            srcBottom = st + requested.tileHeight,
        )
    }
}
