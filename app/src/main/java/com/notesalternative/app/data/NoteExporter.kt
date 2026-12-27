package com.notesalternative.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.net.Uri
import com.notesalternative.app.model.PageImage
import com.notesalternative.app.model.PageOutlineHelper
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.PdfExportPageSelection
import com.notesalternative.app.model.PdfExportQuality
import com.notesalternative.app.model.PdfVectorPathBuilder
import com.notesalternative.app.model.ShapeLayerOrder
import com.notesalternative.app.model.StudyTape
import com.notesalternative.app.model.TemplateRenderer
import com.notesalternative.app.pen.helper.RendererHelper
import com.notesalternative.app.pen.shape.Shape
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Exports pages to PNG or full notebooks (including PDF backgrounds, images/snips, and Onyx Shapes)
 * to crisp multi-page PDF files (both for Sharing, QR transfer, and Save As) using a constant-RAM
 * page-by-page [StreamingPdfWriter] so even 150–500 page notebooks export smoothly without OOM.
 */
object NoteExporter {

    class ExportCancelledException : RuntimeException("Export cancelled")

    data class SavedPdfExportResult(
        val serveFile: File?,
        val savedRelativePath: String,
        val folderDisplayLabel: String,
    ) {
        val fullSavedDisplayPath: String
            get() = "$folderDisplayLabel / $savedRelativePath"
    }

    private const val DEFAULT_EXPORT_W = 1754
    private const val DEFAULT_EXPORT_H = 2480
    private const val ISO_A4_PDF_WIDTH_PT = 595

    @Volatile
    private var pdfBoxInitialized = false

    private fun ensurePdfBoxInitialized(context: Context) {
        if (!pdfBoxInitialized) {
            runCatching {
                PDFBoxResourceLoader.init(context.applicationContext)
                pdfBoxInitialized = true
            }
        }
    }

    fun exportPagePng(
        context: Context,
        notebookTitle: String,
        pageIndex: Int,
        template: PageTemplate,
        pdfPath: String?,
        pdfPageIndex: Int,
        images: List<PageImage>,
        shapes: List<Shape>,
        widthPx: Int,
        heightPx: Int,
    ): File {
        val w = if (widthPx > 0) widthPx else DEFAULT_EXPORT_W
        val h = if (heightPx > 0) heightPx else DEFAULT_EXPORT_H
        val bitmap = renderPageBitmap(w, h, template, pdfPath, pdfPageIndex, images, shapes)
        try {
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeName = sanitizeFilename(notebookTitle)
            val file = File(dir, "${safeName}_page_${pageIndex + 1}.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            return file
        } finally {
            bitmap.recycle()
        }
    }

    fun exportNotebookPdfToTree(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookTitle: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        treeUri: Uri,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(context),
        selectedPageIndices: Set<Int>? = null,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): String {
        val safeName = sanitizeFilename(notebookTitle)
        val fileName = "$safeName.pdf"
        val nb = repository.getNotebook(notebookId)
        val folderSubdir = repository.getCleanFolderPathString(nb?.folderId)
        try {
            StorageSettings.writeFileInSubfolder(
                context = context,
                treeUri = treeUri,
                subfolderName = folderSubdir,
                fileName = fileName,
                mimeType = "application/pdf",
            ) { out ->
                writeNotebookPdfStreaming(
                    context = context,
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            }
        } catch (cancelled: ExportCancelledException) {
            runCatching { StorageSettings.deleteFileInSubfolder(context, treeUri, folderSubdir, fileName) }
            throw cancelled
        }
        return if (folderSubdir != null) "$folderSubdir/$fileName" else fileName
    }

    /**
     * Exports [notebookId] directly into the user's chosen Default PDF Export Folder (if set)
     * OR the public `Documents/Notes Alternative` folder, ALWAYS mirroring the notebook's folder
     * hierarchy (`<Folder>/<Title>.pdf`) so exported PDFs are easy to locate and manage manually.
     */
    fun exportNotebookPdfToOrganizedFolder(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookTitle: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(context),
        selectedPageIndices: Set<Int>? = null,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): SavedPdfExportResult {
        val customTreeUri = StorageSettings.getPdfExportFolderUri(context)
        val folderLabel = StorageSettings.getPdfExportFolderLabel(context)
        if (customTreeUri != null) {
            val relPath = exportNotebookPdfToTree(
                context = context,
                repository = repository,
                notebookId = notebookId,
                notebookTitle = notebookTitle,
                fallbackWidthPx = fallbackWidthPx,
                fallbackHeightPx = fallbackHeightPx,
                treeUri = customTreeUri,
                quality = quality,
                selectedPageIndices = selectedPageIndices,
                isCancelled = isCancelled,
                onProgress = onProgress,
            )
            return SavedPdfExportResult(null, relPath, folderLabel)
        }

        val safeName = sanitizeFilename(notebookTitle)
        val fileName = "$safeName.pdf"
        val nb = repository.getNotebook(notebookId)
        val folderSubdir = repository.getCleanFolderPathString(nb?.folderId)
        val relPath = try {
            StorageSettings.writeFileInDefaultPublicPdfFolder(
                context = context,
                subfolderName = folderSubdir,
                fileName = fileName,
                mimeType = "application/pdf",
            ) { out ->
                writeNotebookPdfStreaming(
                    context = context,
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            }
        } catch (cancelled: ExportCancelledException) {
            runCatching { StorageSettings.deleteFileInDefaultPublicPdfFolder(context, folderSubdir, fileName) }
            throw cancelled
        }
        return SavedPdfExportResult(null, relPath, folderLabel)
    }

    /**
     * Exports [notebookId] for QR transfer:
     *  1) Streams the PDF once into a temporary serving file (constant ~15 MB RAM),
     *  2) Saves a clean, folder-mirrored local copy into the user's chosen Default PDF Folder
     *     (or `Documents/Notes Alternative/<Folder>/<Title>.pdf`),
     *  3) Returns the temporary serving file so [QrShareSheetHelper] can serve it over local Wi-Fi
     *     and immediately delete the temp cache file when the QR dialog closes (leaving zero hidden cache bloat).
     */
    fun exportNotebookPdfForQr(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookTitle: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(context),
        selectedPageIndices: Set<Int>? = null,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): SavedPdfExportResult {
        cleanupStaleTempQrExports(context)
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeName = sanitizeFilename(notebookTitle)
        val fileName = "$safeName.pdf"
        val tempServeFile = File(dir, "qr_${UUID.randomUUID()}.pdf")
        try {
            FileOutputStream(tempServeFile).use { out ->
                writeNotebookPdfStreaming(
                    context = context,
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            }
            if (isCancelled?.invoke() == true) {
                throw ExportCancelledException()
            }

            // Copy finished PDF into the user's chosen/default organized folder
            val nb = repository.getNotebook(notebookId)
            val folderSubdir = repository.getCleanFolderPathString(nb?.folderId)
            val customTreeUri = StorageSettings.getPdfExportFolderUri(context)
            val folderLabel = StorageSettings.getPdfExportFolderLabel(context)
            val savedRelPath = if (customTreeUri != null) {
                StorageSettings.writeFileInSubfolder(
                    context = context,
                    treeUri = customTreeUri,
                    subfolderName = folderSubdir,
                    fileName = fileName,
                    mimeType = "application/pdf",
                ) { out -> copyFileToStream(tempServeFile, out) }
                if (folderSubdir != null) "$folderSubdir/$fileName" else fileName
            } else {
                StorageSettings.writeFileInDefaultPublicPdfFolder(
                    context = context,
                    subfolderName = folderSubdir,
                    fileName = fileName,
                    mimeType = "application/pdf",
                ) { out -> copyFileToStream(tempServeFile, out) }
            }
            return SavedPdfExportResult(
                serveFile = tempServeFile,
                savedRelativePath = savedRelPath,
                folderDisplayLabel = folderLabel,
            )
        } catch (t: Throwable) {
            runCatching { tempServeFile.delete() }
            throw t
        }
    }

    private fun copyFileToStream(src: File, out: OutputStream) {
        FileInputStream(src).use { input ->
            val buf = ByteArray(64 * 1024)
            var n = input.read(buf)
            while (n > 0) {
                out.write(buf, 0, n)
                n = input.read(buf)
            }
        }
    }

    private fun cleanupStaleTempQrExports(context: Context) {
        val dir = File(context.cacheDir, "exports")
        if (!dir.exists()) return
        val cutoff = System.currentTimeMillis() - 2 * 3_600_000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("qr_") && f.lastModified() < cutoff) {
                runCatching { f.delete() }
            }
        }
    }

    fun exportNotebookPdf(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookTitle: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        destinationUri: Uri? = null,
        quality: PdfExportQuality = AppUiPrefs.getPdfExportQuality(context),
        selectedPageIndices: Set<Int>? = null,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
    ): File? {
        if (destinationUri != null) {
            context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                writeNotebookPdfStreaming(
                    context = context,
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            } ?: throw IllegalStateException("Cannot write to selected PDF destination")
            return null
        }

        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeName = sanitizeFilename(notebookTitle)
        val finalFile = File(dir, "$safeName.pdf")
        val tmpFile = File(dir, "$safeName.pdf.tmp")
        try {
            FileOutputStream(tmpFile).use { out ->
                writeNotebookPdfStreaming(
                    context = context,
                    repository = repository,
                    notebookId = notebookId,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    selectedPageIndices = selectedPageIndices,
                    outputStream = out,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
            return finalFile
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        }
    }

    private fun jpegQualityForPreset(quality: PdfExportQuality): Int {
        return when (quality) {
            PdfExportQuality.COMPACT -> 86
            PdfExportQuality.STANDARD -> 90
            PdfExportQuality.SHARP -> 93
            PdfExportQuality.ULTRA -> 96
        }
    }

    private fun writeNotebookPdfStreaming(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality,
        selectedPageIndices: Set<Int>? = null,
        outputStream: OutputStream,
        isCancelled: (() -> Boolean)?,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)?,
    ) {
        val nb = repository.getNotebook(notebookId)
        val pdfPath = nb?.pdfPath
        val allPages: List<PageRecord> = repository.listPages(notebookId)
        val pages: List<PageRecord> = PdfExportPageSelection.filterSelectedPages(allPages, selectedPageIndices)
        val srcPdfFile = if (!pdfPath.isNullOrBlank()) File(pdfPath) else null
        val hasVectorPdfBackground =
            srcPdfFile != null && srcPdfFile.exists() && pages.any { it.pdfPageIndex >= 0 }
        val hasCustomPdfTemplate = pages.any { p ->
            !p.isPdfPage && CustomTemplateStore.getTemplate(context, p.customTemplateId)?.isPdf == true
        }

        // Build clickable PDF Bookmarks (/Outlines) from page titles, handwritten headings, bookmarks & source PDF TOC
        val headings = runCatching { repository.listNotebookHeadings(notebookId) }.getOrDefault(emptyList())
        val pdfOutlineRaw = if (hasVectorPdfBackground && srcPdfFile != null) {
            runCatching { PageOutlineHelper.parsePdfOutline(srcPdfFile) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val exportBookmarks = PdfExportPageSelection.buildExportBookmarks(pages, pdfOutlineRaw, headings)

        if ((srcPdfFile != null && hasVectorPdfBackground) || hasCustomPdfTemplate) {
            ensurePdfBoxInitialized(context)
            var bytesWrittenToOutput = 0L
            val trackingOut = object : OutputStream() {
                override fun write(b: Int) {
                    outputStream.write(b)
                    bytesWrittenToOutput++
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    outputStream.write(b, off, len)
                    bytesWrittenToOutput += len
                }

                override fun flush() = outputStream.flush()
            }
            try {
                PdfBoxVectorExporter.exportPdfBackedNotebook(
                    sourcePdfFile = if (hasVectorPdfBackground) srcPdfFile else null,
                    totalPages = pages.size,
                    outputStream = trackingOut,
                    simplificationPt = quality.vectorSimplificationPt,
                    bookmarks = exportBookmarks,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                ) { pos ->
                    val page = pages[pos]
                    val (w, h) = resolvePagePixelDimensions(page, fallbackWidthPx, fallbackHeightPx)
                    val pdfW = ISO_A4_PDF_WIDTH_PT.toFloat()
                    val pdfH = (pdfW * (h.toFloat() / w.toFloat())).coerceAtLeast(400f)
                    val shapes = repository.loadPageShapes(page.id)
                    val images = repository.listPageImages(page.id)
                    val tapes = repository.listPageTapes(page.id)
                    val customRec = if (!page.isPdfPage) CustomTemplateStore.getTemplate(context, page.customTemplateId) else null
                    val customPdfFile = if (customRec != null && customRec.isPdf) {
                        CustomTemplateStore.getTemplateFile(context, customRec).takeIf { it.exists() }
                    } else {
                        null
                    }
                    val placedImages = ArrayList<PdfBoxVectorExporter.PlacedJpegImage>(images.size + 1)
                    var hasCustomImageBg = false
                    if (customRec != null && !customRec.isPdf) {
                        encodeCustomImageTemplateAsBackground(context, customRec, w, h, quality)?.let {
                            placedImages += it
                            hasCustomImageBg = true
                        }
                    }
                    placedImages += encodePlacedImagesForPdfBox(images, quality)
                    PdfBoxVectorExporter.PageExportSpec(
                        pageWidthPx = w,
                        pageHeightPx = h,
                        pageWidthPt = pdfW,
                        pageHeightPt = pdfH,
                        template = if (customPdfFile != null || hasCustomImageBg) null else page.template,
                        pdfPageIndex = page.pdfPageIndex,
                        strokes = convertShapesToVectorStrokes(shapes),
                        images = placedImages,
                        tapes = convertTapesToVector(tapes),
                        customTemplatePdfFile = customPdfFile,
                    )
                }
                return
            } catch (cancelled: ExportCancelledException) {
                throw cancelled
            } catch (t: Throwable) {
                t.printStackTrace()
                if (bytesWrittenToOutput > 0L) {
                    throw t
                }
                // Corrupt/unsupported source PDF failed before emitting bytes: safely fall back to raster
                writeNotebookPdfRasterFallback(
                    context = context,
                    repository = repository,
                    pdfPath = pdfPath,
                    pages = pages,
                    fallbackWidthPx = fallbackWidthPx,
                    fallbackHeightPx = fallbackHeightPx,
                    quality = quality,
                    bookmarks = exportBookmarks,
                    outputStream = outputStream,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
                return
            }
        }

        // Pure notebook (Blank / Grid / Lined / Dotted / Cornell / Custom Image Template / Boox .note):
        // stream razor-sharp FlateDecode vector pages directly to disk with constant ~2 MB RAM!
        writeNotebookPdfPureVectorStreaming(
            context = context,
            repository = repository,
            pages = pages,
            fallbackWidthPx = fallbackWidthPx,
            fallbackHeightPx = fallbackHeightPx,
            quality = quality,
            bookmarks = exportBookmarks,
            outputStream = outputStream,
            isCancelled = isCancelled,
            onProgress = onProgress,
        )
    }

    private fun writeNotebookPdfPureVectorStreaming(
        context: Context,
        repository: NoteRepository,
        pages: List<PageRecord>,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality,
        bookmarks: List<PdfBoxVectorExporter.PdfBookmarkItem>,
        outputStream: OutputStream,
        isCancelled: (() -> Boolean)?,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)?,
    ) {
        val totalPages = pages.size.coerceAtLeast(1)
        val writer = StreamingPdfWriter(outputStream)

        pages.forEachIndexed { idx, page ->
            if (isCancelled?.invoke() == true) {
                throw ExportCancelledException()
            }
            val (w, h) = resolvePagePixelDimensions(page, fallbackWidthPx, fallbackHeightPx)
            val pdfW = ISO_A4_PDF_WIDTH_PT.toFloat()
            val pdfH = (pdfW * (h.toFloat() / w.toFloat())).coerceAtLeast(400f)

            val shapes = repository.loadPageShapes(page.id)
            val images = repository.listPageImages(page.id)
            val tapes = repository.listPageTapes(page.id)

            val embeddedImages = ArrayList<StreamingPdfWriter.EmbeddedJpegImage>(images.size + 1)
            val placements = ArrayList<PdfVectorPathBuilder.VectorImagePlacement>(images.size + 1)
            var hasCustomImageBg = false
            val customRec = CustomTemplateStore.getTemplate(context, page.customTemplateId)
            if (customRec != null && !customRec.isPdf) {
                encodeCustomImageTemplateAsBackground(context, customRec, w, h, quality)?.let { bg ->
                    embeddedImages += StreamingPdfWriter.EmbeddedJpegImage(
                        resourceName = "ImBg",
                        widthPx = bg.imageWidthPx,
                        heightPx = bg.imageHeightPx,
                        jpegBytes = bg.jpegBytes,
                    )
                    placements += PdfVectorPathBuilder.VectorImagePlacement(
                        resourceName = "ImBg",
                        xPx = bg.xPx,
                        yPx = bg.yPx,
                        widthPx = bg.widthPx,
                        heightPx = bg.heightPx,
                    )
                    hasCustomImageBg = true
                }
            }
            images.forEachIndexed { imgIdx, img ->
                val encoded = encodePageImageToJpeg(img, quality) ?: return@forEachIndexed
                val resName = "Im$imgIdx"
                embeddedImages += StreamingPdfWriter.EmbeddedJpegImage(
                    resourceName = resName,
                    widthPx = encoded.imageWidthPx,
                    heightPx = encoded.imageHeightPx,
                    jpegBytes = encoded.jpegBytes,
                )
                placements += PdfVectorPathBuilder.VectorImagePlacement(
                    resourceName = resName,
                    xPx = img.x,
                    yPx = img.y,
                    widthPx = img.width,
                    heightPx = img.height,
                )
            }

            val built = PdfVectorPathBuilder.buildPageContentStream(
                pageWidthPx = w,
                pageHeightPx = h,
                pageWidthPt = pdfW,
                pageHeightPt = pdfH,
                template = if (hasCustomImageBg) null else page.template,
                backgroundFormName = null,
                backgroundTransform = null,
                images = placements,
                strokes = convertShapesToVectorStrokes(shapes),
                tapes = convertTapesToVector(tapes),
                simplificationPt = quality.vectorSimplificationPt,
            )

            writer.addVectorPage(
                pageWidthPt = pdfW,
                pageHeightPt = pdfH,
                contentStreamBytes = built.bytes,
                usedExtGStates = built.usedExtGStates,
                embeddedImages = embeddedImages,
            )
            onProgress?.invoke(idx + 1, totalPages)
        }
        writer.finish(bookmarks.map { StreamingPdfWriter.BookmarkItem(it.title, it.targetPageIndex) })
    }

    private fun writeNotebookPdfRasterFallback(
        context: Context,
        repository: NoteRepository,
        pdfPath: String?,
        pages: List<PageRecord>,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
        quality: PdfExportQuality,
        bookmarks: List<PdfBoxVectorExporter.PdfBookmarkItem>,
        outputStream: OutputStream,
        isCancelled: (() -> Boolean)?,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)?,
    ) {
        val totalPages = pages.size.coerceAtLeast(1)
        val jpegQuality = jpegQualityForPreset(quality)
        val writer = StreamingPdfWriter(outputStream)
        val jpegBuf = ByteArrayOutputStream(128 * 1024)

        pages.forEachIndexed { idx, page ->
            if (isCancelled?.invoke() == true) {
                throw ExportCancelledException()
            }
            val (w, h) = resolvePagePixelDimensions(page, fallbackWidthPx, fallbackHeightPx)
            val pdfW = ISO_A4_PDF_WIDTH_PT
            val pdfH = (pdfW * (h.toFloat() / w.toFloat())).roundToInt().coerceAtLeast(400)
            val (renderW, renderH) = PdfExportQuality.computeRenderDimensions(w, h, quality)

            val shapes = repository.loadPageShapes(page.id)
            val images = repository.listPageImages(page.id)
            val tapes = repository.listPageTapes(page.id)
            val fullBitmap = renderPageBitmap(
                w,
                h,
                page.template,
                pdfPath,
                page.pdfPageIndex,
                images,
                shapes,
                tapes = tapes,
                context = context,
                customTemplateId = page.customTemplateId,
            )
            val exportBitmap = if (renderW != fullBitmap.width || renderH != fullBitmap.height) {
                try {
                    Bitmap.createScaledBitmap(fullBitmap, renderW, renderH, true)
                } finally {
                    fullBitmap.recycle()
                }
            } else {
                fullBitmap
            }
            val imgW: Int
            val imgH: Int
            val jpegBytes: ByteArray
            try {
                imgW = exportBitmap.width
                imgH = exportBitmap.height
                jpegBuf.reset()
                exportBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, jpegBuf)
                jpegBytes = jpegBuf.toByteArray()
            } finally {
                exportBitmap.recycle()
            }
            writer.addJpegPage(
                pageWidthPt = pdfW,
                pageHeightPt = pdfH,
                imageWidthPx = imgW,
                imageHeightPx = imgH,
                jpegBytes = jpegBytes,
            )
            onProgress?.invoke(idx + 1, totalPages)
        }
        writer.finish(bookmarks.map { StreamingPdfWriter.BookmarkItem(it.title, it.targetPageIndex) })
    }

    private fun resolvePagePixelDimensions(
        page: PageRecord,
        fallbackWidthPx: Int,
        fallbackHeightPx: Int,
    ): Pair<Int, Int> {
        val w = when {
            page.widthPx > 0 -> page.widthPx
            fallbackWidthPx > 0 -> fallbackWidthPx
            else -> DEFAULT_EXPORT_W
        }
        val h = when {
            page.heightPx > 0 -> page.heightPx
            fallbackHeightPx > 0 -> fallbackHeightPx
            else -> DEFAULT_EXPORT_H
        }
        return w to h
    }

    private fun convertShapesToVectorStrokes(shapes: List<Shape>): List<PdfVectorPathBuilder.VectorStroke> {
        if (shapes.isEmpty()) return emptyList()
        val ordered = ShapeLayerOrder.orderedForRender(shapes)
        val out = ArrayList<PdfVectorPathBuilder.VectorStroke>(ordered.size)
        for (shape in ordered) {
            val rawPoints = shape.touchPointList?.points ?: continue
            if (rawPoints.isEmpty()) continue
            val vPts = ArrayList<PdfVectorPathBuilder.VectorPoint>(rawPoints.size)
            for (tp in rawPoints) {
                if (tp == null) continue
                vPts += PdfVectorPathBuilder.VectorPoint(
                    x = tp.x,
                    y = tp.y,
                    pressure = tp.pressure,
                )
            }
            if (vPts.isEmpty()) continue
            val widthPx = runCatching { shape.renderStrokeWidth }
                .getOrElse { shape.strokeWidth * 300f / 25.4f }
                .coerceAtLeast(1.0f)
            out += PdfVectorPathBuilder.VectorStroke(
                shapeType = shape.shapeType,
                argbColor = shape.strokeColor,
                strokeWidthPx = widthPx,
                isDashed = shape.isDashed,
                points = vPts,
            )
        }
        return out
    }

    private fun convertTapesToVector(tapes: List<StudyTape>): List<PdfVectorPathBuilder.VectorTape> {
        if (tapes.isEmpty()) return emptyList()
        return tapes.map {
            PdfVectorPathBuilder.VectorTape(
                xPx = it.x,
                yPx = it.y,
                widthPx = it.width,
                heightPx = it.height,
                revealed = it.revealed,
            )
        }
    }

    private fun encodePlacedImagesForPdfBox(
        images: List<PageImage>,
        quality: PdfExportQuality,
    ): List<PdfBoxVectorExporter.PlacedJpegImage> {
        if (images.isEmpty()) return emptyList()
        val out = ArrayList<PdfBoxVectorExporter.PlacedJpegImage>(images.size)
        for (img in images) {
            encodePageImageToJpeg(img, quality)?.let { out += it }
        }
        return out
    }

    private fun encodePageImageToJpeg(
        img: PageImage,
        quality: PdfExportQuality,
    ): PdfBoxVectorExporter.PlacedJpegImage? {
        val file = File(img.filePath)
        if (!file.exists() || img.width <= 0f || img.height <= 0f) return null

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val rawW = boundsOpts.outWidth
        val rawH = boundsOpts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        val maxEdge = quality.embeddedImageMaxEdgePx.coerceAtLeast(512)
        var sampleSize = 1
        while (maxOf(rawW, rawH) / (sampleSize * 2) >= maxEdge) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        var flattened: Bitmap? = null
        try {
            val curLong = maxOf(decoded.width, decoded.height)
            val targetW: Int
            val targetH: Int
            if (curLong > maxEdge) {
                val ratio = maxEdge.toFloat() / curLong.toFloat()
                targetW = (decoded.width * ratio).roundToInt().coerceAtLeast(1)
                targetH = (decoded.height * ratio).roundToInt().coerceAtLeast(1)
            } else {
                targetW = decoded.width
                targetH = decoded.height
            }

            // Composite onto opaque white so PNG alpha transparency never turns black in JPEG
            flattened = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(flattened)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(
                decoded,
                null,
                RectF(0f, 0f, targetW.toFloat(), targetH.toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )

            val baos = ByteArrayOutputStream(32 * 1024)
            flattened.compress(Bitmap.CompressFormat.JPEG, quality.embeddedImageJpegQuality, baos)
            return PdfBoxVectorExporter.PlacedJpegImage(
                xPx = img.x,
                yPx = img.y,
                widthPx = img.width,
                heightPx = img.height,
                imageWidthPx = targetW,
                imageHeightPx = targetH,
                jpegBytes = baos.toByteArray(),
            )
        } finally {
            decoded.recycle()
            flattened?.recycle()
        }
    }

    private fun encodeCustomImageTemplateAsBackground(
        context: Context,
        rec: CustomTemplateStore.CustomTemplateRecord,
        pageWidthPx: Int,
        pageHeightPx: Int,
        quality: PdfExportQuality,
    ): PdfBoxVectorExporter.PlacedJpegImage? {
        val file = CustomTemplateStore.getTemplateFile(context, rec)
        if (!file.exists()) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val bw = boundsOpts.outWidth.coerceAtLeast(1).toFloat()
        val bh = boundsOpts.outHeight.coerceAtLeast(1).toFloat()
        val scale = minOf(pageWidthPx / bw, pageHeightPx / bh)
        val dw = bw * scale
        val dh = bh * scale
        val dx = (pageWidthPx - dw) * 0.5f
        val dy = (pageHeightPx - dh) * 0.5f
        val pseudoImg = PageImage(
            id = "tpl_${rec.id}",
            pageId = "",
            filePath = file.absolutePath,
            x = dx,
            y = dy,
            width = dw,
            height = dh,
        )
        return encodePageImageToJpeg(pseudoImg, quality)
    }

    internal fun renderPageBitmap(
        width: Int,
        height: Int,
        template: PageTemplate,
        pdfPath: String?,
        pdfPageIndex: Int,
        images: List<PageImage>,
        shapes: List<Shape>,
        colorExport: Boolean = true,
        tapes: List<com.notesalternative.app.model.StudyTape> = emptyList(),
        context: Context? = null,
        customTemplateId: String? = null,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.density = Bitmap.DENSITY_NONE
        val canvas = Canvas(bitmap)

        val drewPdf = if (!pdfPath.isNullOrBlank() && pdfPageIndex >= 0) {
            PdfPageRenderer.drawPdfPageOnCanvas(canvas, pdfPath, pdfPageIndex, width, height)
        } else {
            false
        }
        val drewCustom = if (!drewPdf && context != null && !customTemplateId.isNullOrBlank()) {
            CustomTemplateStore.drawCustomTemplateOnCanvas(context, canvas, customTemplateId, width, height)
        } else {
            false
        }
        if (!drewPdf && !drewCustom) {
            TemplateRenderer.drawTemplate(canvas, width, height, template, null)
        }

        // Draw placed images & PDF snips underneath ink
        val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        for (img in images) {
            val f = File(img.filePath)
            if (!f.exists()) continue
            val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: continue
            try {
                val dst = RectF(img.x, img.y, img.x + img.width, img.y + img.height)
                canvas.drawBitmap(bmp, null, dst, imgPaint)
            } finally {
                bmp.recycle()
            }
        }

        // Draw all native Onyx ink shapes on top
        val helper = RendererHelper()
        val ctx = helper.renderContext
        ctx.bitmap = bitmap
        ctx.canvas = canvas
        ctx.viewPoint = Point(0, 0)
        ctx.isColorExport = colorExport

        for (shape in com.notesalternative.app.model.ShapeLayerOrder.orderedForRender(shapes)) {
            shape.isTransparent = false
            shape.render(ctx)
        }
        if (tapes.isNotEmpty()) {
            com.notesalternative.app.model.StudyTapeRenderer.drawStudyTapes(canvas, tapes, true)
        }
        return bitmap
    }

    private fun sanitizeFilename(raw: String): String {
        return NotebookArchiveCodec.sanitizeFileSegment(raw, "Notes Alternative")
    }
}
