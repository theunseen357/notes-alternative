package com.inkcraft.onyx.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.inkcraft.onyx.model.NotebookRecord
import com.inkcraft.onyx.model.PageRecord
import com.inkcraft.onyx.model.PageTemplate
import com.inkcraft.onyx.model.TemplateRenderer
import com.inkcraft.onyx.pen.data.ShapeFactory
import com.inkcraft.onyx.pen.data.StrokeColor
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Asynchronous live page-thumbnail generator & two-tier (memory LRU + disk PNG) cache
 * powering Paper Editorial notebook covers and the visual Page Manager grid.
 */
object NotebookThumbnailCache {

    // Exact ISO A4 ratio (1754:2480 = 1:1.4139) so thumbnails match editor grids 1:1 without cropping
    private const val THUMB_W = 340
    private const val THUMB_H = 481
    private const val DEFAULT_PAGE_W = 1754f
    private const val DEFAULT_PAGE_H = 2480f
    private const val THUMB_RENDER_VERSION = 2

    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    // Up to 20 MB of crisp 340x481 A4 thumbnails in RAM
    private val memoryCache = object : LruCache<String, Bitmap>(20 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    fun buildNotebookKey(notebook: NotebookRecord): String {
        val hl = StrokeColor.getHighlighterDarknessLevel()
        return "nb${THUMB_RENDER_VERSION}_${notebook.id}_${notebook.updatedAt}_${notebook.defaultTemplate.id}_h$hl"
    }

    fun buildPageKey(page: PageRecord): String {
        val hl = StrokeColor.getHighlighterDarknessLevel()
        return "pg${THUMB_RENDER_VERSION}_${page.id}_${page.updatedAt}_${page.template.id}_${page.pdfPageIndex}_h$hl"
    }

    fun getCached(key: String): Bitmap? {
        val bmp = memoryCache.get(key)
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    fun clearMemoryCache() {
        memoryCache.evictAll()
    }

    fun invalidateAll(context: Context) {
        memoryCache.evictAll()
        val appContext = context.applicationContext
        executor.execute {
            val dir = File(appContext.cacheDir, "thumbs")
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    fun invalidateNotebook(context: Context, notebookId: String) {
        val snap = memoryCache.snapshot()
        val oldPrefix = "nb_${notebookId}_"
        val curPrefix = "nb${THUMB_RENDER_VERSION}_${notebookId}_"
        for (k in snap.keys) {
            if (k.startsWith(curPrefix) || k.startsWith(oldPrefix)) {
                memoryCache.remove(k)
            }
        }
        val appContext = context.applicationContext
        executor.execute {
            val dir = File(appContext.cacheDir, "thumbs")
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith(curPrefix) || f.name.startsWith(oldPrefix)) {
                    f.delete()
                }
            }
        }
    }

    fun loadNotebookCoverAsync(
        context: Context,
        repository: NoteRepository,
        notebook: NotebookRecord,
        onReady: (cacheKey: String, bitmap: Bitmap?) -> Unit,
    ) {
        val key = buildNotebookKey(notebook)
        getCached(key)?.let { cached ->
            onReady(key, cached)
            return
        }

        val appContext = context.applicationContext
        executor.execute {
            val bmp = loadOrRenderNotebookCover(appContext, repository, notebook, key)
            mainHandler.post { onReady(key, bmp) }
        }
    }

    fun loadPageThumbnailAsync(
        context: Context,
        repository: NoteRepository,
        pdfPath: String?,
        page: PageRecord,
        onReady: (cacheKey: String, bitmap: Bitmap?) -> Unit,
    ) {
        val key = buildPageKey(page)
        getCached(key)?.let { cached ->
            onReady(key, cached)
            return
        }

        val appContext = context.applicationContext
        executor.execute {
            val bmp = loadOrRenderPageThumbnail(appContext, repository, pdfPath, page, key)
            mainHandler.post { onReady(key, bmp) }
        }
    }

    private fun loadOrRenderNotebookCover(
        context: Context,
        repository: NoteRepository,
        notebook: NotebookRecord,
        key: String,
    ): Bitmap? {
        val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
        val diskFile = File(dir, "$key.png")
        if (diskFile.exists()) {
            BitmapFactory.decodeFile(diskFile.absolutePath)?.let { decoded ->
                memoryCache.put(key, decoded)
                return decoded
            }
        }

        return try {
            val firstPage = repository.listPages(notebook.id).firstOrNull()
            val bmp = if (firstPage != null) {
                renderPageThumbnailBitmap(repository, notebook.pdfPath, firstPage)
            } else {
                renderTemplateOnlyBitmap(notebook.defaultTemplate)
            }
            memoryCache.put(key, bmp)
            saveDiskAndCleanup(dir, "nb${THUMB_RENDER_VERSION}_${notebook.id}_", diskFile, bmp)
            bmp
        } catch (t: Throwable) {
            t.printStackTrace()
            null
        }
    }

    private fun loadOrRenderPageThumbnail(
        context: Context,
        repository: NoteRepository,
        pdfPath: String?,
        page: PageRecord,
        key: String,
    ): Bitmap? {
        val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
        val diskFile = File(dir, "$key.png")
        if (diskFile.exists()) {
            BitmapFactory.decodeFile(diskFile.absolutePath)?.let { decoded ->
                memoryCache.put(key, decoded)
                return decoded
            }
        }

        return try {
            val bmp = renderPageThumbnailBitmap(repository, pdfPath, page)
            memoryCache.put(key, bmp)
            saveDiskAndCleanup(dir, "pg${THUMB_RENDER_VERSION}_${page.id}_", diskFile, bmp)
            bmp
        } catch (t: Throwable) {
            t.printStackTrace()
            null
        }
    }

    private fun saveDiskAndCleanup(dir: File, prefix: String, destFile: File, bitmap: Bitmap) {
        try {
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith(prefix) && f.name != destFile.name) {
                    f.delete()
                }
            }
            FileOutputStream(destFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
            }
        } catch (_: Throwable) {
            // Disk cache failure is non-fatal
        }
    }

    private fun renderTemplateOnlyBitmap(template: PageTemplate): Bitmap {
        val bmp = Bitmap.createBitmap(THUMB_W, THUMB_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        TemplateRenderer.drawScaledThumbnailTemplate(
            canvas,
            THUMB_W,
            THUMB_H,
            DEFAULT_PAGE_W.toInt(),
            DEFAULT_PAGE_H.toInt(),
            template,
        )
        return bmp
    }

    private fun renderPageThumbnailBitmap(
        repository: NoteRepository,
        pdfPath: String?,
        page: PageRecord,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(THUMB_W, THUMB_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val pageW = if (page.widthPx > 0) page.widthPx.toFloat() else DEFAULT_PAGE_W
        val pageH = if (page.heightPx > 0) page.heightPx.toFloat() else DEFAULT_PAGE_H
        val sx = THUMB_W.toFloat() / pageW
        val sy = THUMB_H.toFloat() / pageH

        val drewPdf = if (!pdfPath.isNullOrBlank() && page.pdfPageIndex >= 0) {
            PdfPageRenderer.drawPdfPageOnCanvas(canvas, pdfPath, page.pdfPageIndex, THUMB_W, THUMB_H)
        } else {
            false
        }
        if (!drewPdf) {
            TemplateRenderer.drawScaledThumbnailTemplate(
                canvas,
                THUMB_W,
                THUMB_H,
                pageW.toInt(),
                pageH.toInt(),
                page.template,
            )
        }

        // 1. Draw placed images & PDF snips
        val images = repository.listPageImages(page.id)
        if (images.isNotEmpty()) {
            val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            for (img in images) {
                val f = File(img.filePath)
                if (!f.exists()) continue
                val dstW = (img.width * sx).roundToInt().coerceAtLeast(16)
                val dstH = (img.height * sy).roundToInt().coerceAtLeast(16)
                val decoded = decodeSampledBitmap(f, dstW, dstH) ?: continue
                try {
                    val dst = RectF(
                        img.x * sx,
                        img.y * sy,
                        (img.x + img.width) * sx,
                        (img.y + img.height) * sy,
                    )
                    canvas.drawBitmap(decoded, null, dst, imgPaint)
                } finally {
                    decoded.recycle()
                }
            }
        }

        // 2. Draw crisp monochrome/colored ink shapes scaled to thumbnail space
        val shapes = repository.loadPageShapes(page.id)
        if (shapes.isNotEmpty()) {
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeJoin = Paint.Join.ROUND
            }
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
            }
            val path = Path()
            for (shape in com.inkcraft.onyx.model.ShapeLayerOrder.orderedForRender(shapes)) {
                val pts = shape.touchPointList?.points ?: continue
                if (pts.isEmpty()) continue

                val isMarker = shape.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
                val rawWidthPx = (shape.strokeWidth * 11.8f) * sx
                val strokeW = if (isMarker) {
                    max(4.5f, rawWidthPx)
                } else {
                    max(1.35f, rawWidthPx.coerceAtMost(7f))
                }

                strokePaint.color = StrokeColor.toEinkDisplayColor(shape.strokeColor, isMarker)
                strokePaint.alpha = if (isMarker) 140 else 255
                strokePaint.strokeWidth = strokeW
                strokePaint.strokeCap = if (isMarker) Paint.Cap.SQUARE else Paint.Cap.ROUND

                if (pts.size == 1) {
                    dotPaint.color = strokePaint.color
                    dotPaint.alpha = strokePaint.alpha
                    canvas.drawCircle(pts[0].x * sx, pts[0].y * sy, strokeW * 0.6f, dotPaint)
                    continue
                }

                path.reset()
                var prevX = pts[0].x * sx
                var prevY = pts[0].y * sy
                path.moveTo(prevX, prevY)
                // Subsample densely sampled strokes for super fast thumbnail rendering
                val step = if (pts.size > 120) 2 else 1
                var i = step
                while (i < pts.size) {
                    val cx = pts[i].x * sx
                    val cy = pts[i].y * sy
                    path.quadTo(prevX, prevY, (prevX + cx) * 0.5f, (prevY + cy) * 0.5f)
                    prevX = cx
                    prevY = cy
                    i += step
                }
                val last = pts.last()
                path.lineTo(last.x * sx, last.y * sy)
                canvas.drawPath(path, strokePaint)
            }
        }

        return bmp
    }

    private fun decodeSampledBitmap(file: File, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= reqWidth &&
                bounds.outHeight / (sample * 2) >= reqHeight
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Draws a crisp miniature monochrome paper template suitable for thumbnails and template picker cards.
     */
    fun drawMiniTemplate(canvas: Canvas, width: Int, height: Int, template: PageTemplate?) {
        if (width <= 0 || height <= 0) return
        canvas.drawColor(Color.WHITE)

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFCCCCCC.toInt()
            style = Paint.Style.STROKE
            strokeWidth = max(1f, width / 220f)
        }
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF888888.toInt()
            style = Paint.Style.STROKE
            strokeWidth = max(1.4f, width / 160f)
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF999999.toInt()
            style = Paint.Style.FILL
        }

        val padX = width * 0.08f
        val padY = height * 0.08f

        when (template ?: PageTemplate.BLANK) {
            PageTemplate.BLANK -> Unit
            PageTemplate.LINED -> {
                val rows = 14
                val step = (height - padY * 2f) / rows
                for (r in 1..rows) {
                    val y = padY + r * step
                    canvas.drawLine(padX, y, width - padX, y, linePaint)
                }
            }
            PageTemplate.WIDE_LINED -> {
                val rows = 9
                val step = (height - padY * 2f) / rows
                for (r in 1..rows) {
                    val y = padY + r * step
                    canvas.drawLine(padX, y, width - padX, y, linePaint)
                }
            }
            PageTemplate.GRID -> {
                val cols = 9
                val step = (width - padX * 2f) / cols
                var x = padX
                while (x <= width - padX + 0.5f) {
                    canvas.drawLine(x, padY, x, height - padY, linePaint)
                    x += step
                }
                var y = padY
                while (y <= height - padY + 0.5f) {
                    canvas.drawLine(padX, y, width - padX, y, linePaint)
                    y += step
                }
            }
            PageTemplate.MEDIUM_GRID -> {
                val cols = 11
                val step = (width - padX * 2f) / cols
                var x = padX
                while (x <= width - padX + 0.5f) {
                    canvas.drawLine(x, padY, x, height - padY, linePaint)
                    x += step
                }
                var y = padY
                while (y <= height - padY + 0.5f) {
                    canvas.drawLine(padX, y, width - padX, y, linePaint)
                    y += step
                }
            }
            PageTemplate.SMALL_GRID -> {
                val cols = 14
                val step = (width - padX * 2f) / cols
                var x = padX
                while (x <= width - padX + 0.5f) {
                    canvas.drawLine(x, padY, x, height - padY, linePaint)
                    x += step
                }
                var y = padY
                while (y <= height - padY + 0.5f) {
                    canvas.drawLine(padX, y, width - padX, y, linePaint)
                    y += step
                }
            }
            PageTemplate.DOTTED -> {
                val cols = 8
                val step = (width - padX * 2f) / cols
                val radius = max(1.1f, width / 170f)
                var y = padY
                while (y <= height - padY + 0.5f) {
                    var x = padX
                    while (x <= width - padX + 0.5f) {
                        canvas.drawCircle(x, y, radius, dotPaint)
                        x += step
                    }
                    y += step
                }
            }
            PageTemplate.CORNELL -> {
                val headerY = height * 0.14f
                val summaryY = height * 0.80f
                val cueX = width * 0.30f

                val rows = 10
                val step = (summaryY - headerY) / (rows + 1)
                for (r in 1..rows) {
                    val y = headerY + r * step
                    canvas.drawLine(cueX + padX * 0.4f, y, width - padX, y, linePaint)
                }
                val sumMid = summaryY + (height - padY - summaryY) * 0.5f
                canvas.drawLine(padX, sumMid, width - padX, sumMid, linePaint)

                canvas.drawLine(padX, headerY, width - padX, headerY, accentPaint)
                canvas.drawLine(padX, summaryY, width - padX, summaryY, accentPaint)
                canvas.drawLine(cueX, headerY, cueX, summaryY, accentPaint)
            }
        }
    }
}
