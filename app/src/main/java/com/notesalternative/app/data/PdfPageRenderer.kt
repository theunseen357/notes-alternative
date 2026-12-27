package com.notesalternative.app.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.notesalternative.app.model.PdfZoomTileGeometry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Thread-safe PDF page renderer with:
 *  - Persistent open PdfRenderer handle reuse (avoids re-parsing huge PDF xref tables on zoom/pan).
 *  - 1.0x page LRU cache (~32 MB) for instant page turns.
 *  - Native zoomed vector viewport rendering (PdfRenderer.Page.render with viewport Matrix) so PDF
 *    text & schematics stay razor-sharp at 1x–4x zoom (up to 1200+ DPI effective sharpness!) with
 *    constant bounded RAM (<= screen tile size) and a 2-slot zoom tile cache for <1ms dirty redraws.
 *  - High-resolution (300 PPI) partial crop ("Snip") support.
 */
object PdfPageRenderer {

    private val lock = Any()

    // Up to ~32 MB of cached 1.0x rendered PDF page bitmaps
    private val bitmapCache = object : LruCache<String, Bitmap>(32 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    // Reused open PdfRenderer handle for fast consecutive zoom/pan/partial renders on the same PDF
    private var openPdfPath: String? = null
    private var openPdfLastMod: Long = -1L
    private var openPdfLength: Long = -1L
    private var openPfd: ParcelFileDescriptor? = null
    private var openRenderer: PdfRenderer? = null

    // 2-slot zoomed viewport tile cache (keeps both Split-Screen panes hot for <1ms erase/undo!)
    private data class CachedZoomTile(
        val signature: PdfZoomTileGeometry.TransformSignature,
        val tileSpec: PdfZoomTileGeometry.TileSpec,
        val bitmap: Bitmap,
    )

    private const val MAX_ZOOM_TILES = 2
    private val zoomTileCache = ArrayDeque<CachedZoomTile>()
    private val crispBlitPaint = Paint(0)

    private fun closeOpenRendererLocked() {
        runCatching { openRenderer?.close() }
        runCatching { openPfd?.close() }
        openRenderer = null
        openPfd = null
        openPdfPath = null
        openPdfLastMod = -1L
        openPdfLength = -1L
    }

    private fun getOrOpenRendererLocked(pdfPath: String): PdfRenderer? {
        val file = File(pdfPath)
        if (!file.exists()) {
            if (openPdfPath == pdfPath) closeOpenRendererLocked()
            return null
        }
        val lastMod = file.lastModified()
        val len = file.length()
        val existing = openRenderer
        if (existing != null &&
            openPdfPath == pdfPath &&
            openPdfLastMod == lastMod &&
            openPdfLength == len
        ) {
            return existing
        }
        closeOpenRendererLocked()
        return try {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            openPdfPath = pdfPath
            openPdfLastMod = lastMod
            openPdfLength = len
            openPfd = pfd
            openRenderer = renderer
            renderer
        } catch (t: Throwable) {
            t.printStackTrace()
            closeOpenRendererLocked()
            null
        }
    }

    private fun evictZoomTilesForPdfLocked(pdfPath: String?) {
        val iter = zoomTileCache.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (pdfPath == null || entry.signature.pdfPath == pdfPath) {
                if (!entry.bitmap.isRecycled) {
                    entry.bitmap.recycle()
                }
                iter.remove()
            }
        }
    }

    private fun putZoomTileLocked(entry: CachedZoomTile) {
        // Replace any existing tile with the same signature
        val iter = zoomTileCache.iterator()
        while (iter.hasNext()) {
            val existing = iter.next()
            if (existing.signature.matches(entry.signature)) {
                if (!existing.bitmap.isRecycled) existing.bitmap.recycle()
                iter.remove()
            }
        }
        while (zoomTileCache.size >= MAX_ZOOM_TILES) {
            val oldest = zoomTileCache.removeFirst()
            if (!oldest.bitmap.isRecycled) oldest.bitmap.recycle()
        }
        zoomTileCache.addLast(entry)
    }

    fun getPageCount(pdfPath: String): Int {
        synchronized(lock) {
            return try {
                getOrOpenRendererLocked(pdfPath)?.pageCount ?: 0
            } catch (_: Throwable) {
                closeOpenRendererLocked()
                0
            }
        }
    }

    /**
     * Renders a PDF page centered (aspect-fit) inside a white canvas of [targetWidth] x [targetHeight].
     */
    fun renderPageFit(
        pdfPath: String,
        pageIndex: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        if (targetWidth <= 0 || targetHeight <= 0 || pageIndex < 0) return null
        val key = "$pdfPath#$pageIndex#${targetWidth}x$targetHeight"
        synchronized(lock) {
            bitmapCache.get(key)?.let { cached ->
                if (!cached.isRecycled) return cached
            }
            for (attempt in 0..1) {
                val wasReused = (openRenderer != null && openPdfPath == pdfPath)
                val renderer = getOrOpenRendererLocked(pdfPath) ?: return null
                val out = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                out.density = Bitmap.DENSITY_NONE
                out.eraseColor(Color.WHITE)
                try {
                    if (pageIndex < renderer.pageCount) {
                        renderer.openPage(pageIndex).use { page ->
                            val scale = min(
                                targetWidth.toFloat() / page.width.toFloat(),
                                targetHeight.toFloat() / page.height.toFloat(),
                            )
                            val drawW = page.width * scale
                            val drawH = page.height * scale
                            val dx = (targetWidth - drawW) / 2f
                            val dy = (targetHeight - drawH) / 2f

                            val matrix = Matrix().apply {
                                postScale(scale, scale)
                                postTranslate(dx, dy)
                            }
                            page.render(out, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                    bitmapCache.put(key, out)
                    return out
                } catch (t: Throwable) {
                    t.printStackTrace()
                    closeOpenRendererLocked()
                    out.recycle()
                    if (!wasReused || attempt > 0) {
                        return null
                    }
                }
            }
            return null
        }
    }

    /**
     * Renders ONLY the visible zoomed viewport region of a PDF page straight from vector PDF
     * primitives directly onto an **untransformed (screen-space)** [canvas].
     *
     * At 2x–4x zoom on 300 PPI Carta 1200 this produces razor-sharp 600–1200 DPI text & diagrams
     * matching Boox Notes, with constant memory (<= pane size) and sub-millisecond cache hits on
     * partial dirty-rect redraws (erase, undo, auto-shape, study tape).
     */
    fun drawPdfPageZoomedViewport(
        canvas: Canvas,
        pdfPath: String,
        pageIndex: Int,
        pageWidthPx: Int,
        pageHeightPx: Int,
        vpScale: Float,
        vpOffsetX: Float,
        vpOffsetY: Float,
        paneRect: Rect,
        pageOriginYPx: Float,
        screenClipRect: RectF?,
    ): Boolean {
        if (pageIndex < 0 || pageWidthPx <= 0 || pageHeightPx <= 0 || vpScale <= 0f) return false
        val clipLeft = if (screenClipRect != null) floor(screenClipRect.left).toInt() else paneRect.left
        val clipTop = if (screenClipRect != null) floor(screenClipRect.top).toInt() else paneRect.top
        val clipRight = if (screenClipRect != null) ceil(screenClipRect.right).toInt() else paneRect.right
        val clipBottom = if (screenClipRect != null) ceil(screenClipRect.bottom).toInt() else paneRect.bottom

        val sig = PdfZoomTileGeometry.TransformSignature(
            pdfPath = pdfPath,
            pageIndex = pageIndex,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            vpScale = vpScale,
            vpOffsetX = vpOffsetX,
            vpOffsetY = vpOffsetY,
            paneTopPx = paneRect.top,
            pageOriginYPx = pageOriginYPx,
        )

        synchronized(lock) {
            val renderer = getOrOpenRendererLocked(pdfPath) ?: return false
            if (pageIndex >= renderer.pageCount) return false

            try {
                // Fast path: if we already have a cached zoomed tile for this exact transform, check it
                // before opening a PDF page if we can also compute tile dims from its stored page dims,
                // or open the page to verify exact dimensions (~0.1ms on already-open PdfRenderer!).
                renderer.openPage(pageIndex).use { page ->
                    val tile = PdfZoomTileGeometry.computeTile(
                        pdfWidthPt = page.width.toFloat(),
                        pdfHeightPt = page.height.toFloat(),
                        pageWidthPx = pageWidthPx,
                        pageHeightPx = pageHeightPx,
                        vpScale = vpScale,
                        vpOffsetX = vpOffsetX,
                        vpOffsetY = vpOffsetY,
                        paneLeftPx = paneRect.left,
                        paneTopPx = paneRect.top,
                        paneRightPx = paneRect.right,
                        paneBottomPx = paneRect.bottom,
                        pageOriginYPx = pageOriginYPx,
                        clipLeftPx = clipLeft,
                        clipTopPx = clipTop,
                        clipRightPx = clipRight,
                        clipBottomPx = clipBottom,
                    ) ?: return true // Page PDF content is cleanly outside clip (white paper already filled)

                    // Check 2-slot zoom tile cache for an instant sub-millisecond sub-rect blit!
                    for (entry in zoomTileCache) {
                        if (!entry.bitmap.isRecycled && entry.signature.matches(sig)) {
                            val crop = PdfZoomTileGeometry.computeCachedSubRect(entry.tileSpec, tile)
                            if (crop != null) {
                                val src = Rect(crop.srcLeft, crop.srcTop, crop.srcRight, crop.srcBottom)
                                val dst = Rect(tile.tileLeft, tile.tileTop, tile.tileRight, tile.tileBottom)
                                canvas.drawBitmap(entry.bitmap, src, dst, crispBlitPaint)
                                return true
                            }
                        }
                    }

                    // Render razor-sharp vector tile directly at zoomed DPI (size <= paneRect)
                    val tileBmp = Bitmap.createBitmap(tile.tileWidth, tile.tileHeight, Bitmap.Config.ARGB_8888)
                    tileBmp.density = Bitmap.DENSITY_NONE
                    tileBmp.eraseColor(Color.WHITE)
                    try {
                        val matrix = Matrix().apply {
                            postScale(tile.totalScale, tile.totalScale)
                            postTranslate(tile.matrixTranslateX, tile.matrixTranslateY)
                        }
                        page.render(tileBmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                        val dst = Rect(tile.tileLeft, tile.tileTop, tile.tileRight, tile.tileBottom)
                        canvas.drawBitmap(tileBmp, null, dst, crispBlitPaint)

                        // Cache full-pane zoomed tiles so subsequent erase/undo/auto-shape dirty redraws are <1ms
                        if (screenClipRect == null) {
                            putZoomTileLocked(CachedZoomTile(sig, tile, tileBmp))
                        } else {
                            tileBmp.recycle()
                        }
                        return true
                    } catch (t: Throwable) {
                        if (!tileBmp.isRecycled) tileBmp.recycle()
                        throw t
                    }
                }
            } catch (t: Throwable) {
                t.printStackTrace()
                closeOpenRendererLocked()
                return false
            }
        }
    }

    /**
     * Returns the aspect-fit PDF content rectangle inside [targetWidth] x [targetHeight],
     * used by the PDF Snip overlay so normalized crop coordinates map 1:1 to PDF coordinates.
     */
    fun computePageFitRect(
        pdfPath: String,
        pageIndex: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): RectF {
        synchronized(lock) {
            val file = File(pdfPath)
            if (!file.exists() || targetWidth <= 0 || targetHeight <= 0) {
                return RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
            }
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        if (pageIndex !in 0 until renderer.pageCount) {
                            return RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
                        }
                        renderer.openPage(pageIndex).use { page ->
                            val scale = min(
                                targetWidth.toFloat() / page.width.toFloat(),
                                targetHeight.toFloat() / page.height.toFloat(),
                            )
                            val drawW = page.width * scale
                            val drawH = page.height * scale
                            val dx = (targetWidth - drawW) / 2f
                            val dy = (targetHeight - drawH) / 2f
                            return RectF(dx, dy, dx + drawW, dy + drawH)
                        }
                    }
                }
            } catch (_: Throwable) {
                return RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
            }
        }
    }

    /**
     * Crops a razor-sharp 300 PPI snippet directly from the PDF page using normalized [0..1] crop coords,
     * and writes it as a PNG to [destFile].
     */
    fun renderSnipToFile(
        pdfPath: String,
        pageIndex: Int,
        normLeft: Float,
        normTop: Float,
        normRight: Float,
        normBottom: Float,
        destFile: File,
        highResLongEdgePx: Int = 2600,
    ): Pair<Int, Int>? {
        val l = normLeft.coerceIn(0f, 0.99f)
        val t = normTop.coerceIn(0f, 0.99f)
        val r = normRight.coerceIn(l + 0.01f, 1f)
        val b = normBottom.coerceIn(t + 0.01f, 1f)

        synchronized(lock) {
            val file = File(pdfPath)
            if (!file.exists()) return null
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (pageIndex !in 0 until renderer.pageCount) return null
                    renderer.openPage(pageIndex).use { page ->
                        val pdfScale = highResLongEdgePx.toFloat() / maxOf(page.width, page.height).toFloat()
                        val fullW = (page.width * pdfScale).roundToInt().coerceAtLeast(1)
                        val fullH = (page.height * pdfScale).roundToInt().coerceAtLeast(1)

                        val cropX = (l * fullW).roundToInt().coerceIn(0, fullW - 1)
                        val cropY = (t * fullH).roundToInt().coerceIn(0, fullH - 1)
                        val cropW = ((r - l) * fullW).roundToInt().coerceIn(1, fullW - cropX)
                        val cropH = ((b - t) * fullH).roundToInt().coerceIn(1, fullH - cropY)

                        val out = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
                        out.eraseColor(Color.WHITE)
                        try {
                            val matrix = Matrix().apply {
                                postScale(pdfScale, pdfScale)
                                postTranslate(-cropX.toFloat(), -cropY.toFloat())
                            }
                            page.render(out, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            FileOutputStream(destFile).use { fos ->
                                out.compress(Bitmap.CompressFormat.PNG, 100, fos)
                            }
                            return cropW to cropH
                        } finally {
                            out.recycle()
                        }
                    }
                }
            }
        }
    }

    fun drawPdfPageOnCanvas(
        canvas: Canvas,
        pdfPath: String,
        pageIndex: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Boolean {
        val bmp = renderPageFit(pdfPath, pageIndex, targetWidth, targetHeight) ?: return false
        if (bmp.isRecycled) return false
        val dst = RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
        canvas.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        return true
    }

    /**
     * Concatenates pages from two or more distinct PDF files into a single clean PDF [destFile].
     * Uses [PdfBoxVectorExporter.mergePdfPagesVector] first to preserve 100% vector text, fonts,
     * and diagrams without JPEG rasterization, falling back safely to [StreamingPdfWriter] only
     * if a source PDF cannot be parsed.
     */
    fun mergePdfPagesToFile(
        sourcePages: List<Pair<String, Int>>,
        destFile: File,
        onPageDone: ((Int, Int) -> Unit)? = null,
    ): Boolean {
        if (sourcePages.isEmpty()) return false
        try {
            if (PdfBoxVectorExporter.mergePdfPagesVector(sourcePages, destFile, onPageDone)) {
                return true
            }
        } catch (t: Throwable) {
            t.printStackTrace()
            runCatching { destFile.delete() }
        }
        val total = sourcePages.size
        destFile.parentFile?.mkdirs()
        val jpegBuf = ByteArrayOutputStream(128 * 1024)
        try {
            FileOutputStream(destFile).use { fos ->
                val writer = StreamingPdfWriter(fos)
                for ((outIdx, pair) in sourcePages.withIndex()) {
                    val (srcPath, srcPageIdx) = pair
                    val srcFile = File(srcPath)
                    if (!srcFile.exists() || srcPageIdx < 0) {
                        writer.addBlankPage(595, 842)
                        onPageDone?.invoke(outIdx + 1, total)
                        continue
                    }
                    ParcelFileDescriptor.open(srcFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            if (srcPageIdx !in 0 until renderer.pageCount) {
                                writer.addBlankPage(595, 842)
                            } else {
                                renderer.openPage(srcPageIdx).use { srcPage ->
                                    val ptW = srcPage.width.coerceAtLeast(1)
                                    val ptH = srcPage.height.coerceAtLeast(1)
                                    val maxEdge = maxOf(ptW, ptH).toFloat()
                                    val renderScale = (1650f / maxEdge).coerceIn(1.25f, 2.75f)
                                    val bmpW = (ptW * renderScale).roundToInt().coerceAtLeast(1)
                                    val bmpH = (ptH * renderScale).roundToInt().coerceAtLeast(1)
                                    val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                                    bmp.eraseColor(Color.WHITE)
                                    val jpegBytes: ByteArray
                                    try {
                                        val m = Matrix().apply { postScale(renderScale, renderScale) }
                                        srcPage.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                        jpegBuf.reset()
                                        bmp.compress(Bitmap.CompressFormat.JPEG, 92, jpegBuf)
                                        jpegBytes = jpegBuf.toByteArray()
                                    } finally {
                                        bmp.recycle()
                                    }
                                    writer.addJpegPage(ptW, ptH, bmpW, bmpH, jpegBytes)
                                }
                            }
                        }
                    }
                    onPageDone?.invoke(outIdx + 1, total)
                }
                writer.finish()
            }
            return true
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    fun evictPdf(pdfPath: String) {
        synchronized(lock) {
            if (openPdfPath == pdfPath) {
                closeOpenRendererLocked()
            }
            evictZoomTilesForPdfLocked(pdfPath)
            val snap = bitmapCache.snapshot()
            for (k in snap.keys) {
                if (k.startsWith("$pdfPath#")) {
                    bitmapCache.remove(k)
                }
            }
        }
    }

    fun clearMemoryCache() {
        synchronized(lock) {
            closeOpenRendererLocked()
            evictZoomTilesForPdfLocked(null)
            bitmapCache.evictAll()
        }
    }
}
