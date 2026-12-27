package com.notesalternative.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.notesalternative.app.model.NotebookRecord
import com.notesalternative.app.model.PagePreviewGeometry
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.TemplateRenderer
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.data.StrokeColor
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * High-resolution, low-latency asynchronous page thumbnail generator & two-tier (memory LRU + disk)
 * cache powering Paper Editorial notebook covers and the visual Page Manager grid.
 *
 * Key optimizations for 300 PPI Carta 1200 E-Ink (Boox Go 10.3):
 *  - Exact ISO A4 540x764 resolution (2.5x sharper than 340x481) in compact RGB_565 (2 B/px).
 *  - Multi-core LIFO priority worker pool: visible cards jump ahead of scrolled-past cards, and
 *    off-screen cards cancel in 0 ms via [isStillNeeded].
 *  - Zero-allocation streaming stroke decoder ([ShapeCodec.decodeCompactStrokes]) running lock-free
 *    in parallel across CPU cores with sub-pixel vertex decimation.
 *  - Non-blocking background disk cache writes: rendered bitmaps appear on screen immediately
 *    without waiting for PNG compression.
 */
object NotebookThumbnailCache {

    // Exact ISO A4 ratio (1754:2480 = 1:1.4139) at razor-sharp 540x764 in compact RGB_565 (~825 KB)
    private const val THUMB_W = PagePreviewGeometry.BASE_THUMB_WIDTH_PX
    private const val SEARCH_PREVIEW_W = PagePreviewGeometry.SEARCH_PREVIEW_WIDTH_PX
    private const val THUMB_H = 764
    private const val DEFAULT_PAGE_W = PagePreviewGeometry.DEFAULT_A4_WIDTH_PX.toFloat()
    private const val DEFAULT_PAGE_H = PagePreviewGeometry.DEFAULT_A4_HEIGHT_PX.toFloat()
    private const val THUMB_RENDER_VERSION = 6
    private const val SEARCH_PREVIEW_RENDER_VERSION = 1
    private const val STROKE_DECIMATE_DIST_SQ = 0.36f // 0.6 px in 540x764 thumbnail space (< 2px on page)

    private const val PRIORITY_VISIBLE = 1
    private const val PRIORITY_PREFETCH = 0

    private val seqCounter = AtomicLong(0L)

    private class PriorityRenderTask(
        val priority: Int,
        val seq: Long,
        private val action: () -> Unit,
    ) : Runnable, Comparable<PriorityRenderTask> {
        override fun run() = action()
        override fun compareTo(other: PriorityRenderTask): Int {
            // Higher priority first; within same priority, newest request first (LIFO) so fast scrolling stays instant!
            if (priority != other.priority) return other.priority.compareTo(priority)
            return other.seq.compareTo(seq)
        }
    }

    private val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(3, 4)
    private val renderExecutor = ThreadPoolExecutor(
        workerCount,
        workerCount,
        30L,
        TimeUnit.SECONDS,
        PriorityBlockingQueue(),
    ).apply {
        allowCoreThreadTimeOut(true)
    }

    private val diskWriterExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    // Deduplicates concurrent render requests for the exact same thumbnail key
    private data class PendingListener(
        val isStillNeeded: () -> Boolean,
        val onReady: ((String, Bitmap?) -> Unit)?,
    )
    private val inFlightListeners = ConcurrentHashMap<String, MutableList<PendingListener>>()

    // Up to 28 MB of crisp 540x764 RGB_565 thumbnails in RAM (~34 full-resolution previews)
    private val memoryCache = object : LruCache<String, Bitmap>(28 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    fun buildNotebookKey(notebook: NotebookRecord): String {
        val hl = StrokeColor.getHighlighterDarknessLevel()
        val tplTag = notebook.defaultTemplateRef.replace(':', '_')
        return "nb${THUMB_RENDER_VERSION}_${notebook.id}_${notebook.updatedAt}_${tplTag}_h$hl"
    }

    fun buildPageKey(
        page: PageRecord,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
    ): String {
        val hl = StrokeColor.getHighlighterDarknessLevel()
        val dimTag = if (editorWidthPx > 0 && editorHeightPx > 0) {
            "${editorWidthPx}x${editorHeightPx}"
        } else {
            "${page.widthPx}x${page.heightPx}"
        }
        val tplTag = page.templateRef.replace(':', '_')
        return "pg${THUMB_RENDER_VERSION}_${page.id}_${page.updatedAt}_${tplTag}_${page.pdfPageIndex}_${dimTag}_h$hl"
    }

    fun buildSearchPreviewKey(
        page: PageRecord,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
    ): String {
        val hl = StrokeColor.getHighlighterDarknessLevel()
        val dimTag = if (editorWidthPx > 0 && editorHeightPx > 0) {
            "${editorWidthPx}x${editorHeightPx}"
        } else {
            "${page.widthPx}x${page.heightPx}"
        }
        val tplTag = page.templateRef.replace(':', '_')
        return "sp${SEARCH_PREVIEW_RENDER_VERSION}_${page.id}_${page.updatedAt}_${tplTag}_${page.pdfPageIndex}_${dimTag}_h$hl"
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
        diskWriterExecutor.execute {
            val dir = File(appContext.cacheDir, "thumbs")
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    fun invalidateNotebook(context: Context, notebookId: String) {
        val snap = memoryCache.snapshot()
        val oldPrefix1 = "nb_${notebookId}_"
        val oldPrefix2 = "nb2_${notebookId}_"
        val oldPrefix3 = "nb3_${notebookId}_"
        val oldPrefix4 = "nb4_${notebookId}_"
        val oldPrefix5 = "nb5_${notebookId}_"
        val curPrefix = "nb${THUMB_RENDER_VERSION}_${notebookId}_"
        for (k in snap.keys) {
            if (k.startsWith(curPrefix) ||
                k.startsWith(oldPrefix5) ||
                k.startsWith(oldPrefix4) ||
                k.startsWith(oldPrefix3) ||
                k.startsWith(oldPrefix2) ||
                k.startsWith(oldPrefix1)
            ) {
                memoryCache.remove(k)
            }
        }
        val appContext = context.applicationContext
        diskWriterExecutor.execute {
            val dir = File(appContext.cacheDir, "thumbs")
            dir.listFiles()?.forEach { f ->
                val n = f.name
                val isStaleVersion = n.startsWith("nb_") || n.startsWith("nb2_") || n.startsWith("nb3_") || n.startsWith("nb4_") || n.startsWith("nb5_") ||
                    n.startsWith("pg_") || n.startsWith("pg2_") || n.startsWith("pg3_") || n.startsWith("pg4_") || n.startsWith("pg5_")
                if (isStaleVersion || n.startsWith(curPrefix)) {
                    f.delete()
                }
            }
        }
    }

    fun loadNotebookCoverAsync(
        context: Context,
        repository: NoteRepository,
        notebook: NotebookRecord,
        isStillNeeded: () -> Boolean = { true },
        onReady: (cacheKey: String, bitmap: Bitmap?) -> Unit,
    ) {
        val key = buildNotebookKey(notebook)
        getCached(key)?.let { cached ->
            onReady(key, cached)
            return
        }

        val appContext = context.applicationContext
        enqueueRender(
            key = key,
            priority = PRIORITY_VISIBLE,
            isStillNeeded = isStillNeeded,
            onReady = onReady,
        ) {
            loadOrRenderNotebookCover(appContext, repository, notebook, key)
        }
    }

    fun loadPageThumbnailAsync(
        context: Context,
        repository: NoteRepository,
        pdfPath: String?,
        page: PageRecord,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
        isStillNeeded: () -> Boolean = { true },
        onReady: (cacheKey: String, bitmap: Bitmap?) -> Unit,
    ) {
        val key = buildPageKey(page, editorWidthPx, editorHeightPx)
        getCached(key)?.let { cached ->
            onReady(key, cached)
            return
        }

        val appContext = context.applicationContext
        enqueueRender(
            key = key,
            priority = PRIORITY_VISIBLE,
            isStillNeeded = isStillNeeded,
            onReady = onReady,
        ) {
            loadOrRenderPageThumbnail(appContext, repository, pdfPath, page, key, editorWidthPx, editorHeightPx, highResSearchPreview = false)
        }
    }

    /**
     * Loads a razor-sharp `860x1216` Search Result preview rendered with true-to-life natural
     * pen stroke weights (no heavy 4-column thumbnail thickening or upscaling blur).
     */
    fun loadSearchPreviewAsync(
        context: Context,
        repository: NoteRepository,
        pdfPath: String?,
        page: PageRecord,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
        isStillNeeded: () -> Boolean = { true },
        onReady: (cacheKey: String, bitmap: Bitmap?) -> Unit,
    ) {
        val key = buildSearchPreviewKey(page, editorWidthPx, editorHeightPx)
        getCached(key)?.let { cached ->
            onReady(key, cached)
            return
        }

        val appContext = context.applicationContext
        enqueueRender(
            key = key,
            priority = PRIORITY_VISIBLE,
            isStillNeeded = isStillNeeded,
            onReady = onReady,
        ) {
            loadOrRenderPageThumbnail(appContext, repository, pdfPath, page, key, editorWidthPx, editorHeightPx, highResSearchPreview = true)
        }
    }

    /**
     * Low-priority background look-ahead warmer so upcoming rows in Page Overview appear instantaneously.
     */
    fun prefetchPageThumbnail(
        context: Context,
        repository: NoteRepository,
        pdfPath: String?,
        page: PageRecord,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
    ) {
        val key = buildPageKey(page, editorWidthPx, editorHeightPx)
        if (getCached(key) != null || inFlightListeners.containsKey(key)) return
        val appContext = context.applicationContext
        enqueueRender(
            key = key,
            priority = PRIORITY_PREFETCH,
            isStillNeeded = { getCached(key) == null },
            onReady = null,
        ) {
            loadOrRenderPageThumbnail(appContext, repository, pdfPath, page, key, editorWidthPx, editorHeightPx, highResSearchPreview = false)
        }
    }

    fun prefetchSearchPreview(
        context: Context,
        repository: NoteRepository,
        pdfPath: String?,
        page: PageRecord,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
    ) {
        val key = buildSearchPreviewKey(page, editorWidthPx, editorHeightPx)
        if (getCached(key) != null || inFlightListeners.containsKey(key)) return
        val appContext = context.applicationContext
        enqueueRender(
            key = key,
            priority = PRIORITY_PREFETCH,
            isStillNeeded = { getCached(key) == null },
            onReady = null,
        ) {
            loadOrRenderPageThumbnail(appContext, repository, pdfPath, page, key, editorWidthPx, editorHeightPx, highResSearchPreview = true)
        }
    }

    private fun enqueueRender(
        key: String,
        priority: Int,
        isStillNeeded: () -> Boolean,
        onReady: ((String, Bitmap?) -> Unit)?,
        producer: () -> Bitmap?,
    ) {
        var shouldSubmit = false
        inFlightListeners.compute(key) { _, existing ->
            val listener = PendingListener(isStillNeeded, onReady)
            if (existing == null) {
                shouldSubmit = true
                mutableListOf(listener)
            } else {
                // If upgrading a queued prefetch to visible priority, submit a high-priority runner too
                if (priority == PRIORITY_VISIBLE && existing.none { it.onReady != null }) {
                    shouldSubmit = true
                }
                existing += listener
                existing
            }
        }
        if (!shouldSubmit) return

        renderExecutor.execute(
            PriorityRenderTask(priority, seqCounter.incrementAndGet()) {
                var result: Bitmap? = null
                try {
                    val alreadyCached = getCached(key)
                    if (alreadyCached != null) {
                        result = alreadyCached
                    } else {
                        val stillNeeded = inFlightListeners[key]?.any { it.isStillNeeded() } ?: isStillNeeded()
                        if (stillNeeded) {
                            result = producer()
                        }
                    }
                } catch (t: Throwable) {
                    t.printStackTrace()
                } finally {
                    val listeners = inFlightListeners.remove(key)
                    val bmp = result ?: getCached(key)
                    if (!listeners.isNullOrEmpty() && bmp != null) {
                        mainHandler.post {
                            for (l in listeners) {
                                l.onReady?.invoke(key, bmp)
                            }
                        }
                    }
                }
            },
        )
    }

    private fun loadOrRenderNotebookCover(
        context: Context,
        repository: NoteRepository,
        notebook: NotebookRecord,
        key: String,
    ): Bitmap? {
        val dir = File(context.cacheDir, "thumbs")
        val diskFile = File(dir, "$key.png")
        decodeCachedDiskThumbnail(diskFile)?.let { decoded ->
            memoryCache.put(key, decoded)
            return decoded
        }

        return try {
            val firstPage = repository.listPages(notebook.id).firstOrNull()
            val bmp = if (firstPage != null) {
                renderPageThumbnailBitmap(context, repository, notebook.pdfPath, firstPage, 0, 0)
            } else {
                renderTemplateOnlyBitmap(context, notebook.defaultTemplate, notebook.defaultCustomTemplateId)
            }
            memoryCache.put(key, bmp)
            saveDiskAsync(dir, diskFile, bmp)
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
        editorWidthPx: Int,
        editorHeightPx: Int,
        highResSearchPreview: Boolean = false,
    ): Bitmap? {
        val dir = File(context.cacheDir, "thumbs")
        val diskFile = File(dir, "$key.png")
        decodeCachedDiskThumbnail(diskFile)?.let { decoded ->
            memoryCache.put(key, decoded)
            return decoded
        }

        return try {
            val bmp = renderPageThumbnailBitmap(
                context = context,
                repository = repository,
                pdfPath = pdfPath,
                page = page,
                editorWidthPx = editorWidthPx,
                editorHeightPx = editorHeightPx,
                highResSearchPreview = highResSearchPreview,
            )
            memoryCache.put(key, bmp)
            saveDiskAsync(dir, diskFile, bmp)
            bmp
        } catch (t: Throwable) {
            t.printStackTrace()
            null
        }
    }

    private fun decodeCachedDiskThumbnail(diskFile: File): Bitmap? {
        if (!diskFile.exists()) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(diskFile.absolutePath, opts)
        }.getOrNull()
    }

    /**
     * Persists the crisp lossless thumbnail asynchronously so the UI never waits on PNG encoding.
     */
    private fun saveDiskAsync(dir: File, destFile: File, bitmap: Bitmap) {
        diskWriterExecutor.execute {
            try {
                if (bitmap.isRecycled) return@execute
                if (!dir.exists()) dir.mkdirs()
                val tmp = File(dir, "${destFile.name}.tmp")
                FileOutputStream(tmp).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                if (!tmp.renameTo(destFile)) {
                    tmp.delete()
                }
            } catch (_: Throwable) {
                // Disk cache write failure is non-fatal
            }
        }
    }

    private fun renderTemplateOnlyBitmap(
        context: Context,
        template: PageTemplate,
        customTemplateId: String? = null,
    ): Bitmap {
        val (measuredW, measuredH) = AppUiPrefs.getLastMeasuredCanvasSizePx(context)
        val effW = if (measuredW > 0) measuredW else DEFAULT_PAGE_W.toInt()
        val effH = if (measuredH > 0) measuredH else DEFAULT_PAGE_H.toInt()
        val (thumbW, thumbH) = PagePreviewGeometry.computeThumbnailPixelSize(effW, effH, THUMB_W)
        val bmp = Bitmap.createBitmap(thumbW, thumbH, Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        val drewCustom = !customTemplateId.isNullOrBlank() &&
            CustomTemplateStore.drawCustomTemplateOnCanvas(context, canvas, customTemplateId, thumbW, thumbH)
        if (!drewCustom) {
            TemplateRenderer.drawScaledThumbnailTemplate(
                canvas,
                thumbW,
                thumbH,
                effW,
                effH,
                template,
            )
        }
        return bmp
    }

    private fun renderPageThumbnailBitmap(
        context: Context,
        repository: NoteRepository,
        pdfPath: String?,
        page: PageRecord,
        editorWidthPx: Int,
        editorHeightPx: Int,
        highResSearchPreview: Boolean = false,
    ): Bitmap {
        val (measuredW, measuredH) = AppUiPrefs.getLastMeasuredCanvasSizePx(context)
        val (effW, effH) = PagePreviewGeometry.resolveEffectivePageDimensions(
            pageWidthPx = page.widthPx,
            pageHeightPx = page.heightPx,
            editorOverrideW = editorWidthPx,
            editorOverrideH = editorHeightPx,
            deviceMeasuredW = measuredW,
            deviceMeasuredH = measuredH,
        )
        val targetBaseW = if (highResSearchPreview) SEARCH_PREVIEW_W else THUMB_W
        val (thumbW, thumbH) = PagePreviewGeometry.computeThumbnailPixelSize(effW, effH, targetBaseW)
        val bmp = Bitmap.createBitmap(thumbW, thumbH, Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val pageW = effW.toFloat()
        val pageH = effH.toFloat()
        val sx = thumbW.toFloat() / pageW
        val sy = thumbH.toFloat() / pageH

        val drewPdf = if (!pdfPath.isNullOrBlank() && page.pdfPageIndex >= 0) {
            PdfPageRenderer.drawPdfPageOnCanvas(canvas, pdfPath, page.pdfPageIndex, thumbW, thumbH)
        } else {
            false
        }
        val drewCustom = if (!drewPdf && !page.customTemplateId.isNullOrBlank()) {
            CustomTemplateStore.drawCustomTemplateOnCanvas(context, canvas, page.customTemplateId, thumbW, thumbH)
        } else {
            false
        }
        if (!drewPdf && !drewCustom) {
            TemplateRenderer.drawScaledThumbnailTemplate(
                canvas,
                thumbW,
                thumbH,
                effW,
                effH,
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

        // 2. Zero-allocation lock-free stroke streaming + sub-pixel decimation
        val rawBlob = repository.loadRawShapesBlob(page.id)
        if (rawBlob.size >= 4) {
            val strokes = ShapeCodec.decodeCompactStrokes(rawBlob, sx, sy, STROKE_DECIMATE_DIST_SQ)
            if (strokes.isNotEmpty()) {
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeJoin = Paint.Join.ROUND
                }
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                }
                val path = Path()

                fun drawStrokeList(markersOnly: Boolean) {
                    for (stroke in strokes) {
                        val isMarker = stroke.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
                        if (isMarker != markersOnly) continue
                        val count = stroke.pointCount
                        if (count <= 0) continue
                        val xy = stroke.xy

                        val strokeW = if (highResSearchPreview) {
                            PagePreviewGeometry.computeSearchPreviewStrokeWidthPx(
                                strokeWidthMm = stroke.strokeWidth,
                                scaleX = sx,
                                isMarker = isMarker,
                            )
                        } else {
                            PagePreviewGeometry.computeThumbnailStrokeWidthPx(
                                strokeWidthMm = stroke.strokeWidth,
                                scaleX = sx,
                                isMarker = isMarker,
                            )
                        }

                        strokePaint.color = StrokeColor.toEinkDisplayColor(stroke.strokeColor, isMarker)
                        strokePaint.alpha = if (isMarker) 150 else 255
                        strokePaint.strokeWidth = strokeW
                        if (stroke.dashed) {
                            val dashOn = max(5.5f, strokeW * 3.4f)
                            val dashOff = max(4.0f, strokeW * 2.4f)
                            strokePaint.strokeCap = Paint.Cap.BUTT
                            strokePaint.pathEffect = DashPathEffect(floatArrayOf(dashOn, dashOff), 0f)
                        } else {
                            strokePaint.strokeCap = if (isMarker) Paint.Cap.SQUARE else Paint.Cap.ROUND
                            strokePaint.pathEffect = null
                        }

                        if (count == 1) {
                            dotPaint.color = strokePaint.color
                            dotPaint.alpha = strokePaint.alpha
                            canvas.drawCircle(xy[0], xy[1], strokeW * 0.55f, dotPaint)
                            continue
                        }

                        path.rewind()
                        path.moveTo(xy[0], xy[1])
                        var i = 1
                        while (i < count) {
                            val idx = i * 2
                            path.lineTo(xy[idx], xy[idx + 1])
                            i++
                        }
                        canvas.drawPath(path, strokePaint)
                    }
                }

                // Pass 1: Highlighters behind regular ink; Pass 2: Crisp ink on top
                drawStrokeList(markersOnly = true)
                drawStrokeList(markersOnly = false)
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
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Draws a crisp miniature monochrome paper template suitable for small template picker icon cards.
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
