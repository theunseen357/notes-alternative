package com.notesalternative.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.util.LruCache
import com.notesalternative.app.model.PageTemplate
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Persistent library & high-performance renderer for user-imported Custom Page Templates
 * (single-page Vector PDFs or crisp high-resolution PNG/JPG images such as university homework
 * headers, lab report forms, Bode/semi-log graph paper, or Smith charts).
 *
 * Storage layout under `<filesDir>/custom_templates/`:
 *  - `index.txt`  — atomic pipe-delimited manifest (`tpl|<id>|<name>|<fileName>|<isPdf>|<createdAt>`)
 *  - `<id>.pdf`   — single-page standalone vector PDF (extracted via PDFBox so 100-page source PDFs
 *                   store only the chosen page at ~30–120 KB and stay razor-sharp at any zoom!)
 *  - `<id>.png`   — white-composited, A4-capped (max 1754x2480) PNG for image templates
 *  - `thumbs/`    — compact miniature previews for instant horizontal template picker rendering
 */
object CustomTemplateStore {

    const val CUSTOM_PREFIX = "custom:"
    private const val DIR_NAME = "custom_templates"
    private const val INDEX_FILE = "index.txt"
    private const val MAX_IMAGE_WIDTH_PX = 1754
    private const val MAX_IMAGE_HEIGHT_PX = 2480
    private const val MINI_PREVIEW_W = 160
    private const val MINI_PREVIEW_H = 226

    data class CustomTemplateRecord(
        val id: String,
        val name: String,
        val fileName: String,
        val isPdf: Boolean,
        val createdAt: Long,
    )

    private val lock = Any()
    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    // Up to 10 MB of decoded image templates & mini previews in RAM
    private val bitmapCache = object : LruCache<String, Bitmap>(10 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    // ---- Pure JVM-testable reference & index helpers ----

    @JvmStatic
    fun isCustomTemplateRef(raw: String?): Boolean {
        return !raw.isNullOrBlank() && raw.startsWith(CUSTOM_PREFIX) && raw.length > CUSTOM_PREFIX.length
    }

    @JvmStatic
    fun parseCustomTemplateId(raw: String?): String? {
        if (!isCustomTemplateRef(raw)) return null
        return raw!!.substring(CUSTOM_PREFIX.length).trim().takeIf { it.isNotEmpty() }
    }

    @JvmStatic
    fun toTemplateRef(template: PageTemplate?, customTemplateId: String?): String {
        val cleanCustom = customTemplateId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanCustom != null) {
            return "$CUSTOM_PREFIX$cleanCustom"
        }
        return (template ?: PageTemplate.BLANK).id
    }

    fun sanitizeTemplateName(raw: String, fallback: String = "Custom Template"): String {
        val cleaned = raw
            .replace('|', ' ')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(40)
            .trim()
        return if (cleaned.isEmpty()) fallback else cleaned
    }

    internal fun serializeIndex(records: List<CustomTemplateRecord>): String {
        val sb = StringBuilder()
        for (r in records) {
            sb.append("tpl|")
                .append(r.id.replace("|", "_")).append('|')
                .append(sanitizeTemplateName(r.name)).append('|')
                .append(r.fileName.replace("|", "_")).append('|')
                .append(if (r.isPdf) "1" else "0").append('|')
                .append(r.createdAt).append('\n')
        }
        return sb.toString()
    }

    internal fun parseIndex(text: String): List<CustomTemplateRecord> {
        val out = ArrayList<CustomTemplateRecord>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("tpl|")) continue
            val parts = trimmed.split('|')
            if (parts.size < 6) continue
            val id = parts[1].trim()
            val name = parts[2].trim()
            val fileName = parts[3].trim()
            val isPdf = parts[4].trim() == "1"
            val createdAt = parts[5].trim().toLongOrNull() ?: 0L
            if (id.isNotEmpty() && fileName.isNotEmpty()) {
                out += CustomTemplateRecord(
                    id = id,
                    name = name.ifEmpty { "Custom Template" },
                    fileName = fileName,
                    isPdf = isPdf,
                    createdAt = createdAt,
                )
            }
        }
        return out
    }

    // ---- Directory & CRUD ----

    private fun rootDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    private fun thumbsDir(context: Context): File =
        File(rootDir(context), "thumbs").apply { mkdirs() }

    fun getTemplateFile(context: Context, record: CustomTemplateRecord): File =
        File(rootDir(context), record.fileName)

    fun getTemplateFileById(context: Context, customId: String?): File? {
        if (customId.isNullOrBlank()) return null
        val rec = getTemplate(context, customId) ?: return null
        val f = getTemplateFile(context, rec)
        return if (f.exists() && f.isFile) f else null
    }

    fun listTemplates(context: Context): List<CustomTemplateRecord> = synchronized(lock) {
        val dir = rootDir(context)
        val idxFile = File(dir, INDEX_FILE)
        if (!idxFile.exists()) return emptyList()
        val parsed = runCatching { parseIndex(idxFile.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())
        parsed.filter { File(dir, it.fileName).exists() }
    }

    fun getTemplate(context: Context, id: String?): CustomTemplateRecord? {
        if (id.isNullOrBlank()) return null
        return listTemplates(context).firstOrNull { it.id == id }
    }

    @JvmStatic
    fun getDisplayLabel(context: Context, template: PageTemplate?, customTemplateId: String?): String {
        if (!customTemplateId.isNullOrBlank()) {
            val rec = getTemplate(context, customTemplateId)
            if (rec != null) return rec.name
            return "Custom Template"
        }
        return (template ?: PageTemplate.BLANK).label
    }

    private fun saveIndexLocked(context: Context, records: List<CustomTemplateRecord>) {
        val dir = rootDir(context)
        val target = File(dir, INDEX_FILE)
        val tmp = File(dir, "$INDEX_FILE.tmp")
        tmp.writeText(serializeIndex(records), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun renameTemplate(context: Context, id: String, newName: String): CustomTemplateRecord? = synchronized(lock) {
        val cleanName = sanitizeTemplateName(newName)
        val list = listTemplates(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = list[idx].copy(name = cleanName)
        list[idx] = updated
        saveIndexLocked(context, list)
        updated
    }

    fun deleteTemplate(context: Context, id: String): Boolean = synchronized(lock) {
        val list = listTemplates(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val removed = list.removeAt(idx)
        saveIndexLocked(context, list)
        runCatching { getTemplateFile(context, removed).delete() }
        runCatching { File(thumbsDir(context), "${removed.id}.png").delete() }
        evictTemplateBitmaps(removed.id)
        PdfPageRenderer.clearMemoryCache()
        true
    }

    fun getTemplateSizeBytes(context: Context, record: CustomTemplateRecord): Long {
        val f = getTemplateFile(context, record)
        return if (f.exists()) f.length() else 0L
    }

    // ---- Import from Image or PDF ----

    /**
     * Imports a user image (`PNG` / `JPG` / `WebP`) as a reusable Custom Page Template,
     * downscaling safely to at most 300 PPI ISO A4 (`1754x2480`) and compositing onto pure white.
     */
    fun importFromImageUri(
        context: Context,
        uri: Uri,
        displayName: String,
    ): CustomTemplateRecord {
        val appCtx = context.applicationContext
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appCtx.contentResolver.openInputStream(uri)?.use { ins ->
            BitmapFactory.decodeStream(ins, null, bounds)
        } ?: throw IllegalStateException("Cannot open selected image")
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) {
            throw IllegalStateException("Unsupported or unreadable image file")
        }

        var sample = 1
        while ((srcW / (sample * 2)) >= MAX_IMAGE_WIDTH_PX && (srcH / (sample * 2)) >= MAX_IMAGE_HEIGHT_PX) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = appCtx.contentResolver.openInputStream(uri)?.use { ins ->
            BitmapFactory.decodeStream(ins, null, decodeOpts)
        } ?: throw IllegalStateException("Could not decode selected image")

        val scale = min(
            1f,
            min(
                MAX_IMAGE_WIDTH_PX.toFloat() / decoded.width.coerceAtLeast(1),
                MAX_IMAGE_HEIGHT_PX.toFloat() / decoded.height.coerceAtLeast(1),
            ),
        )
        val outW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
        val outH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
        val flattened = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(flattened)
            c.drawColor(Color.WHITE)
            c.drawBitmap(decoded, null, Rect(0, 0, outW, outH), filterPaint)
        } finally {
            decoded.recycle()
        }

        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val fileName = "$id.png"
        val destFile = File(rootDir(appCtx), fileName)
        try {
            FileOutputStream(destFile).use { fos ->
                flattened.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
        } finally {
            flattened.recycle()
        }

        val record = CustomTemplateRecord(
            id = id,
            name = sanitizeTemplateName(displayName),
            fileName = fileName,
            isPdf = false,
            createdAt = System.currentTimeMillis(),
        )
        synchronized(lock) {
            val list = listTemplates(appCtx).toMutableList()
            list += record
            saveIndexLocked(appCtx, list)
        }
        generateMiniPreviewThumb(appCtx, record)
        return record
    }

    /**
     * Imports a single page (`pageIndex0Based`) from a PDF URI as a true 100% Vector Custom Template.
     * Extracts ONLY the chosen page into a lightweight standalone 1-page vector `.pdf` via PDFBox.
     */
    fun importFromPdfUri(
        context: Context,
        uri: Uri,
        pageIndex0Based: Int,
        displayName: String,
    ): CustomTemplateRecord {
        val appCtx = context.applicationContext
        val tmpSrc = File(appCtx.cacheDir, "tpl_import_${UUID.randomUUID()}.pdf")
        try {
            appCtx.contentResolver.openInputStream(uri)?.use { ins ->
                FileOutputStream(tmpSrc).use { fos ->
                    ins.copyTo(fos)
                }
            } ?: throw IllegalStateException("Cannot open selected PDF")

            val pageCount = PdfPageRenderer.getPageCount(tmpSrc.absolutePath).coerceAtLeast(1)
            val safeIdx = pageIndex0Based.coerceIn(0, pageCount - 1)

            val id = UUID.randomUUID().toString().replace("-", "").take(12)
            val fileName = "$id.pdf"
            val destFile = File(rootDir(appCtx), fileName)

            val extractedVector = runCatching {
                PdfBoxVectorExporter.mergePdfPagesVector(
                    sourcePages = listOf(tmpSrc.absolutePath to safeIdx),
                    destFile = destFile,
                )
            }.getOrDefault(false)

            if (!extractedVector || !destFile.exists() || destFile.length() < 64L) {
                if (pageCount == 1) {
                    tmpSrc.copyTo(destFile, overwrite = true)
                } else {
                    // Last-resort raster fallback if source PDF has broken xref
                    val pngName = "$id.png"
                    val pngFile = File(rootDir(appCtx), pngName)
                    val bmp = Bitmap.createBitmap(MAX_IMAGE_WIDTH_PX, MAX_IMAGE_HEIGHT_PX, Bitmap.Config.ARGB_8888)
                    val ok = try {
                        val c = Canvas(bmp)
                        c.drawColor(Color.WHITE)
                        val drew = PdfPageRenderer.drawPdfPageOnCanvas(c, tmpSrc.absolutePath, safeIdx, MAX_IMAGE_WIDTH_PX, MAX_IMAGE_HEIGHT_PX)
                        if (drew) {
                            FileOutputStream(pngFile).use { fos ->
                                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                            }
                        }
                        drew
                    } finally {
                        bmp.recycle()
                    }
                    if (!ok) {
                        throw IllegalStateException("Could not render page ${safeIdx + 1} of PDF")
                    }
                    runCatching { destFile.delete() }
                    val record = CustomTemplateRecord(
                        id = id,
                        name = sanitizeTemplateName(displayName),
                        fileName = pngName,
                        isPdf = false,
                        createdAt = System.currentTimeMillis(),
                    )
                    synchronized(lock) {
                        val list = listTemplates(appCtx).toMutableList()
                        list += record
                        saveIndexLocked(appCtx, list)
                    }
                    generateMiniPreviewThumb(appCtx, record)
                    return record
                }
            }

            val record = CustomTemplateRecord(
                id = id,
                name = sanitizeTemplateName(displayName),
                fileName = fileName,
                isPdf = true,
                createdAt = System.currentTimeMillis(),
            )
            synchronized(lock) {
                val list = listTemplates(appCtx).toMutableList()
                list += record
                saveIndexLocked(appCtx, list)
            }
            generateMiniPreviewThumb(appCtx, record)
            return record
        } finally {
            runCatching { tmpSrc.delete() }
        }
    }

    /**
     * Installs (or preserves if already present) a custom template embedded inside a `.notesalt`
     * archive during local or Google Drive restore so restored notebooks keep their exact paper!
     */
    fun installTemplateFromArchive(
        context: Context,
        id: String,
        name: String,
        fileName: String,
        isPdf: Boolean,
        bytes: ByteArray,
    ): CustomTemplateRecord = synchronized(lock) {
        val appCtx = context.applicationContext
        val existing = getTemplate(appCtx, id)
        if (existing != null && getTemplateFile(appCtx, existing).exists()) {
            return existing
        }
        val safeFileName = "${id.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.${if (isPdf) "pdf" else "png"}"
        val dest = File(rootDir(appCtx), safeFileName)
        dest.writeBytes(bytes)
        val record = CustomTemplateRecord(
            id = id,
            name = sanitizeTemplateName(name),
            fileName = safeFileName,
            isPdf = isPdf,
            createdAt = System.currentTimeMillis(),
        )
        val list = listTemplates(appCtx).filterNot { it.id == id }.toMutableList()
        list += record
        saveIndexLocked(appCtx, list)
        generateMiniPreviewThumb(appCtx, record)
        record
    }

    // ---- Rendering on Live Canvas, Zoomed Viewport, Thumbnails & Mini Cards ----

    /**
     * Draws a custom PDF template at crisp zoomed viewport resolution (identical to native PDF
     * zoom sharpness!). Returns `true` if drawn; returns `false` for image templates or missing IDs.
     */
    @JvmStatic
    fun drawCustomTemplateZoomedViewport(
        context: Context,
        canvas: Canvas,
        customTemplateId: String?,
        pageWidthPx: Int,
        pageHeightPx: Int,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        paneRect: Rect,
        originY: Float,
        dirtyRect: RectF?,
    ): Boolean {
        if (customTemplateId.isNullOrBlank()) return false
        val rec = getTemplate(context, customTemplateId) ?: return false
        if (!rec.isPdf) return false
        val f = getTemplateFile(context, rec)
        if (!f.exists()) return false
        return PdfPageRenderer.drawPdfPageZoomedViewport(
            canvas = canvas,
            pdfPath = f.absolutePath,
            pageIndex = 0,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            vpScale = scale,
            vpOffsetX = offsetX,
            vpOffsetY = offsetY,
            paneRect = paneRect,
            pageOriginYPx = originY,
            screenClipRect = dirtyRect,
        )
    }

    /**
     * Draws a custom template (Vector PDF or Image) aspect-fitted cleanly inside `[0..width, 0..height]`.
     */
    @JvmStatic
    fun drawCustomTemplateOnCanvas(
        context: Context,
        canvas: Canvas,
        customTemplateId: String?,
        width: Int,
        height: Int,
    ): Boolean {
        if (customTemplateId.isNullOrBlank() || width <= 0 || height <= 0) return false
        val rec = getTemplate(context, customTemplateId) ?: return false
        val f = getTemplateFile(context, rec)
        if (!f.exists()) return false

        if (rec.isPdf) {
            return PdfPageRenderer.drawPdfPageOnCanvas(canvas, f.absolutePath, 0, width, height)
        }
        val bmp = getOrDecodeImageTemplate(rec.id, f) ?: return false
        drawAspectFitOnWhite(canvas, bmp, width, height)
        return true
    }

    /**
     * Draws a fast miniature preview inside [com.notesalternative.app.ui.TemplatePreviewView] cards.
     */
    fun drawMiniPreview(
        context: Context,
        canvas: Canvas,
        width: Int,
        height: Int,
        customTemplateId: String?,
    ): Boolean {
        if (customTemplateId.isNullOrBlank() || width <= 0 || height <= 0) return false
        val rec = getTemplate(context, customTemplateId) ?: return false
        val cacheKey = "mini_${rec.id}"
        var bmp = bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }
        if (bmp == null) {
            val thumbFile = File(thumbsDir(context), "${rec.id}.png")
            if (thumbFile.exists()) {
                bmp = runCatching { BitmapFactory.decodeFile(thumbFile.absolutePath) }.getOrNull()
            }
            if (bmp == null) {
                bmp = generateMiniPreviewThumb(context, rec)
            }
            if (bmp != null) {
                bitmapCache.put(cacheKey, bmp)
            }
        }
        if (bmp == null || bmp.isRecycled) return false
        drawAspectFitOnWhite(canvas, bmp, width, height)
        return true
    }

    fun getStorageDir(context: Context): File = rootDir(context)

    /**
     * Atomically replaces all custom templates on disk from [stagedTemplatesDir] (extracted from a
     * `backup.zip` archive) and clears memory caches so restored templates render immediately.
     */
    fun replaceAllFromStaging(context: Context, stagedTemplatesDir: File): Int = synchronized(lock) {
        val targetDir = rootDir(context)
        targetDir.listFiles()?.forEach { f ->
            runCatching { f.deleteRecursively() }
        }
        stagedTemplatesDir.listFiles()?.forEach { src ->
            if (src.isFile) {
                val dst = File(targetDir, src.name)
                src.copyTo(dst, overwrite = true)
            }
        }
        clearMemoryCache()
        PdfPageRenderer.clearMemoryCache()
        listTemplates(context).size
    }

    fun clearMemoryCache() {
        bitmapCache.evictAll()
    }

    private fun evictTemplateBitmaps(id: String) {
        bitmapCache.remove("full_$id")
        bitmapCache.remove("mini_$id")
    }

    private fun getOrDecodeImageTemplate(id: String, file: File): Bitmap? {
        val key = "full_$id"
        bitmapCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        val decoded = runCatching {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull() ?: return null
        bitmapCache.put(key, decoded)
        return decoded
    }

    private fun generateMiniPreviewThumb(context: Context, rec: CustomTemplateRecord): Bitmap? {
        val srcFile = getTemplateFile(context, rec)
        if (!srcFile.exists()) return null
        val bmp = Bitmap.createBitmap(MINI_PREVIEW_W, MINI_PREVIEW_H, Bitmap.Config.RGB_565)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val ok = if (rec.isPdf) {
            PdfPageRenderer.drawPdfPageOnCanvas(c, srcFile.absolutePath, 0, MINI_PREVIEW_W, MINI_PREVIEW_H)
        } else {
            val full = runCatching { BitmapFactory.decodeFile(srcFile.absolutePath) }.getOrNull()
            if (full != null) {
                try {
                    drawAspectFitOnWhite(c, full, MINI_PREVIEW_W, MINI_PREVIEW_H)
                    true
                } finally {
                    full.recycle()
                }
            } else {
                false
            }
        }
        if (!ok) {
            bmp.recycle()
            return null
        }
        runCatching {
            val dest = File(thumbsDir(context), "${rec.id}.png")
            FileOutputStream(dest).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 95, fos) }
        }
        return bmp
    }

    private fun drawAspectFitOnWhite(canvas: Canvas, bmp: Bitmap, targetW: Int, targetH: Int) {
        canvas.drawColor(Color.WHITE)
        val bw = bmp.width.coerceAtLeast(1).toFloat()
        val bh = bmp.height.coerceAtLeast(1).toFloat()
        val scale = min(targetW / bw, targetH / bh)
        val dw = bw * scale
        val dh = bh * scale
        val left = (targetW - dw) * 0.5f
        val top = (targetH - dh) * 0.5f
        canvas.drawBitmap(bmp, null, RectF(left, top, left + dw, top + dh), filterPaint)
    }
}
