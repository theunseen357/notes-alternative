package com.notesalternative.app.data

import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.PdfVectorPathBuilder
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFCloneUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Vector-preserving PDF exporter for PDF-backed notebooks (e.g., Moodle lab manuals,
 * lecture slides, exams, and textbooks — optionally mixed with inserted blank/grid pages).
 *
 * Key engineering properties:
 *  - Preserves 100% of the source PDF's vector text (searchable & selectable), embedded Hebrew/Latin
 *    fonts, vector schematics, and original images at native quality by importing each source page
 *    as a normalized Form XObject (`/Subtype /Form`) using ONE shared [PDFCloneUtility] so shared
 *    fonts and resources are copied ONCE rather than duplicated per page.
 *  - Overlays all user handwriting, highlighters (`/BM /Multiply`), placed images/snips, and
 *    Study Tapes as compact FlateDecode PDF vector paths aligned 1:1 with the editor canvas.
 *  - Supports mixed notebooks (reordered/duplicated PDF pages + inserted template pages) cleanly.
 *  - Uses bounded mixed RAM + temp-file spillover (`MemoryUsageSetting.setupMixed(24 MB)`) so even
 *    large 150–300 page textbooks export reliably without OOM.
 *  - Zero `android.graphics` dependencies — 100% JVM unit-testable on real PDFs!
 */
object PdfBoxVectorExporter {

    private const val MAX_MAIN_MEMORY_BYTES = 24L * 1024L * 1024L

    data class PageExportSpec(
        val pageWidthPx: Int,
        val pageHeightPx: Int,
        val pageWidthPt: Float,
        val pageHeightPt: Float,
        val template: PageTemplate?,
        val pdfPageIndex: Int,
        val strokes: List<PdfVectorPathBuilder.VectorStroke>,
        val images: List<PlacedJpegImage>,
        val tapes: List<PdfVectorPathBuilder.VectorTape>,
        val customTemplatePdfFile: File? = null,
    )

    data class PlacedJpegImage(
        val xPx: Float,
        val yPx: Float,
        val widthPx: Float,
        val heightPx: Float,
        val imageWidthPx: Int,
        val imageHeightPx: Int,
        val jpegBytes: ByteArray,
    )

    data class PdfBookmarkItem(
        val title: String,
        val targetPageIndex: Int,
        val level: Int = 0,
    )

    private data class CachedSourceForm(
        val formStream: COSStream,
        val llx: Float,
        val lly: Float,
        val urx: Float,
        val ury: Float,
        val rotationDeg: Int,
    )

    /**
     * Exports a PDF-backed notebook into [outputStream] by streaming page specs lazily from
     * [loadPageSpec] (keeping only one page's strokes/images in memory at a time), optionally
     * embedding clickable PDF Bookmarks (`/Outlines`) from [bookmarks].
     */
    fun exportPdfBackedNotebook(
        sourcePdfFile: File?,
        totalPages: Int,
        outputStream: OutputStream,
        simplificationPt: Float = 0.16f,
        bookmarks: List<PdfBookmarkItem> = emptyList(),
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
        loadPageSpec: (pagePosition: Int) -> PageExportSpec,
    ) {
        val safeTotal = totalPages.coerceAtLeast(0)
        val srcMem = MemoryUsageSetting.setupMixed(MAX_MAIN_MEMORY_BYTES)
        val outMem = MemoryUsageSetting.setupMixed(MAX_MAIN_MEMORY_BYTES)

        val srcDoc: PDDocument? = if (sourcePdfFile != null && sourcePdfFile.exists()) {
            PDDocument.load(sourcePdfFile, "", srcMem).also { d ->
                if (d.isEncrypted) d.isAllSecurityToBeRemoved = true
            }
        } else {
            null
        }
        val openCustomDocs = LinkedHashMap<String, Pair<PDDocument, PDFCloneUtility>>()
        val cachedCustomForms = HashMap<String, CachedSourceForm>()

        try {
            PDDocument(outMem).use { outDoc ->
                val cloner = PDFCloneUtility(outDoc)
                val sharedExtGStates = HashMap<String, COSDictionary>()
                val cachedSourceForms = HashMap<Int, CachedSourceForm>()
                val copyBuf = ByteArray(16 * 1024)

                for (pos in 0 until safeTotal) {
                    if (isCancelled?.invoke() == true) {
                        throw NoteExporter.ExportCancelledException()
                    }
                    val spec = loadPageSpec(pos)
                    val outPage = PDPage(PDRectangle(spec.pageWidthPt, spec.pageHeightPt))
                    val resources = COSDictionary()
                    val xObjects = COSDictionary()

                    // 1. Background PDF page OR Vector Custom PDF Template imported as a reusable vector Form XObject
                    var bgFormName: String? = null
                    var bgTransform: PdfVectorPathBuilder.PdfBackgroundTransform? = null
                    if (srcDoc != null && spec.pdfPageIndex in 0 until srcDoc.numberOfPages) {
                        val cached = cachedSourceForms.getOrPut(spec.pdfPageIndex) {
                            importSourcePageAsForm(
                                srcDoc = srcDoc,
                                srcPageIndex = spec.pdfPageIndex,
                                outDoc = outDoc,
                                cloner = cloner,
                                copyBuf = copyBuf,
                            )
                        }
                        bgTransform = PdfVectorPathBuilder.computePdfBackgroundTransform(
                            llx = cached.llx,
                            lly = cached.lly,
                            urx = cached.urx,
                            ury = cached.ury,
                            rotationDeg = cached.rotationDeg,
                            outWidthPt = spec.pageWidthPt,
                            outHeightPt = spec.pageHeightPt,
                        )
                        bgFormName = "BgPdf"
                        xObjects.setItem(COSName.getPDFName(bgFormName), cached.formStream)
                    } else if (spec.customTemplatePdfFile != null && spec.customTemplatePdfFile.exists()) {
                        val tplPath = spec.customTemplatePdfFile.absolutePath
                        val cached = cachedCustomForms.getOrPut(tplPath) {
                            val (tplDoc, tplCloner) = openCustomDocs.getOrPut(tplPath) {
                                val d = PDDocument.load(spec.customTemplatePdfFile, "", MemoryUsageSetting.setupMixed(8L * 1024L * 1024L))
                                if (d.isEncrypted) d.isAllSecurityToBeRemoved = true
                                d to PDFCloneUtility(outDoc)
                            }
                            importSourcePageAsForm(
                                srcDoc = tplDoc,
                                srcPageIndex = 0,
                                outDoc = outDoc,
                                cloner = tplCloner,
                                copyBuf = copyBuf,
                            )
                        }
                        bgTransform = PdfVectorPathBuilder.computePdfBackgroundTransform(
                            llx = cached.llx,
                            lly = cached.lly,
                            urx = cached.urx,
                            ury = cached.ury,
                            rotationDeg = cached.rotationDeg,
                            outWidthPt = spec.pageWidthPt,
                            outHeightPt = spec.pageHeightPt,
                        )
                        bgFormName = "BgPdf"
                        xObjects.setItem(COSName.getPDFName(bgFormName), cached.formStream)
                    }

                    // 2. Placed images & PDF snips underneath ink
                    val imgPlacements = ArrayList<PdfVectorPathBuilder.VectorImagePlacement>(spec.images.size)
                    spec.images.forEachIndexed { idx, img ->
                        if (img.jpegBytes.isNotEmpty() && img.widthPx > 0f && img.heightPx > 0f) {
                            val resName = "Im$idx"
                            val imgStream = createJpegImageStream(outDoc, img)
                            xObjects.setItem(COSName.getPDFName(resName), imgStream)
                            imgPlacements += PdfVectorPathBuilder.VectorImagePlacement(
                                resourceName = resName,
                                xPx = img.xPx,
                                yPx = img.yPx,
                                widthPx = img.widthPx,
                                heightPx = img.heightPx,
                            )
                        }
                    }

                    // 3. Build compact vector content stream (background Do + template + images + strokes + tapes)
                    val built = PdfVectorPathBuilder.buildPageContentStream(
                        pageWidthPx = spec.pageWidthPx,
                        pageHeightPx = spec.pageHeightPx,
                        pageWidthPt = spec.pageWidthPt,
                        pageHeightPt = spec.pageHeightPt,
                        template = if (bgFormName != null) null else spec.template,
                        backgroundFormName = bgFormName,
                        backgroundTransform = bgTransform,
                        images = imgPlacements,
                        strokes = spec.strokes,
                        tapes = spec.tapes,
                        simplificationPt = simplificationPt,
                    )

                    if (built.usedExtGStates.isNotEmpty()) {
                        val extGsDict = COSDictionary()
                        for (gsName in built.usedExtGStates) {
                            val gsDict = sharedExtGStates.getOrPut(gsName) { createExtGStateDict(gsName) }
                            extGsDict.setItem(COSName.getPDFName(gsName), gsDict)
                        }
                        resources.setItem(COSName.EXT_G_STATE, extGsDict)
                    }
                    if (xObjects.size() > 0) {
                        resources.setItem(COSName.XOBJECT, xObjects)
                    }
                    outPage.cosObject.setItem(COSName.RESOURCES, resources)

                    val contentStream = outDoc.document.createCOSStream()
                    contentStream.createOutputStream(COSName.FLATE_DECODE).use { os ->
                        os.write(built.bytes)
                    }
                    outPage.cosObject.setItem(COSName.CONTENTS, contentStream)
                    outDoc.addPage(outPage)

                    onProgress?.invoke(pos + 1, safeTotal.coerceAtLeast(1))
                }

                if (outDoc.numberOfPages == 0) {
                    outDoc.addPage(PDPage(PDRectangle.A4))
                }
                if (bookmarks.isNotEmpty()) {
                    attachDocumentOutline(outDoc, bookmarks)
                }
                if (isCancelled?.invoke() == true) {
                    throw NoteExporter.ExportCancelledException()
                }
                outDoc.save(outputStream)
                outputStream.flush()
            }
        } finally {
            runCatching { srcDoc?.close() }
            for ((doc, _) in openCustomDocs.values) {
                runCatching { doc.close() }
            }
        }
    }

    /**
     * Vector-preserving merge of pages from two or more PDF files into [destFile].
     * Preserves 100% of original vector text, fonts (deduplicated per source PDF), vector
     * diagrams, and embedded images without rasterizing to JPEG.
     */
    fun mergePdfPagesVector(
        sourcePages: List<Pair<String, Int>>,
        destFile: File,
        onPageDone: ((Int, Int) -> Unit)? = null,
    ): Boolean {
        if (sourcePages.isEmpty()) return false
        val total = sourcePages.size
        destFile.parentFile?.mkdirs()
        val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")
        val openDocs = LinkedHashMap<String, Pair<PDDocument, PDFCloneUtility>>()
        val cachedForms = HashMap<Pair<String, Int>, CachedSourceForm>()
        val copyBuf = ByteArray(16 * 1024)

        try {
            PDDocument(MemoryUsageSetting.setupMixed(MAX_MAIN_MEMORY_BYTES)).use { outDoc ->
                for ((outIdx, pair) in sourcePages.withIndex()) {
                    val (srcPath, srcPageIdx) = pair
                    val srcFile = File(srcPath)
                    if (!srcFile.exists() || srcPageIdx < 0) {
                        outDoc.addPage(PDPage(PDRectangle.A4))
                        onPageDone?.invoke(outIdx + 1, total)
                        continue
                    }
                    val (srcDoc, cloner) = openDocs.getOrPut(srcPath) {
                        val doc = PDDocument.load(srcFile, "", MemoryUsageSetting.setupMixed(12L * 1024L * 1024L))
                        if (doc.isEncrypted) {
                            doc.isAllSecurityToBeRemoved = true
                        }
                        doc to PDFCloneUtility(outDoc)
                    }
                    if (srcPageIdx !in 0 until srcDoc.numberOfPages) {
                        outDoc.addPage(PDPage(PDRectangle.A4))
                        onPageDone?.invoke(outIdx + 1, total)
                        continue
                    }

                    val cached = cachedForms.getOrPut(srcPath to srcPageIdx) {
                        importSourcePageAsForm(srcDoc, srcPageIdx, outDoc, cloner, copyBuf)
                    }
                    val normRot = ((cached.rotationDeg % 360) + 360) % 360
                    val rawW = kotlin.math.abs(cached.urx - cached.llx).coerceAtLeast(1f)
                    val rawH = kotlin.math.abs(cached.ury - cached.lly).coerceAtLeast(1f)
                    val visW = if (normRot == 90 || normRot == 270) rawH else rawW
                    val visH = if (normRot == 90 || normRot == 270) rawW else rawH

                    val outPage = PDPage(PDRectangle(visW, visH))
                    val resources = COSDictionary()
                    val xObjects = COSDictionary()
                    xObjects.setItem(COSName.getPDFName("BgPdf"), cached.formStream)
                    resources.setItem(COSName.XOBJECT, xObjects)
                    outPage.cosObject.setItem(COSName.RESOURCES, resources)

                    val contentStream = outDoc.document.createCOSStream()
                    contentStream.createOutputStream(COSName.FLATE_DECODE).use { os ->
                        os.write("q 1 0 0 1 0 0 cm /BgPdf Do Q\n".toByteArray(StandardCharsets.US_ASCII))
                    }
                    outPage.cosObject.setItem(COSName.CONTENTS, contentStream)
                    outDoc.addPage(outPage)
                    onPageDone?.invoke(outIdx + 1, total)
                }

                FileOutputStream(tmpFile).use { fos ->
                    outDoc.save(fos)
                    fos.flush()
                }
            }
            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            return true
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        } finally {
            for ((doc, _) in openDocs.values) {
                runCatching { doc.close() }
            }
        }
    }

    private fun attachDocumentOutline(
        outDoc: PDDocument,
        bookmarks: List<PdfBookmarkItem>,
    ) {
        val valid = bookmarks.filter {
            it.title.isNotBlank() && it.targetPageIndex in 0 until outDoc.numberOfPages
        }
        if (valid.isEmpty()) return

        val outline = PDDocumentOutline()
        outDoc.documentCatalog.documentOutline = outline

        // Stack of (level, PDOutlineItem) to preserve nested hierarchy cleanly
        val parentStack = ArrayDeque<Pair<Int, PDOutlineItem>>()
        for (bm in valid) {
            val item = PDOutlineItem().apply {
                title = bm.title.trim().take(160)
                destination = PDPageFitDestination().apply {
                    page = outDoc.getPage(bm.targetPageIndex)
                }
            }
            while (parentStack.isNotEmpty() && parentStack.last().first >= bm.level) {
                parentStack.removeLast()
            }
            if (parentStack.isEmpty()) {
                outline.addLast(item)
            } else {
                parentStack.last().second.addLast(item)
            }
            parentStack.addLast(bm.level to item)
        }
        outline.openNode()
    }

    private fun importSourcePageAsForm(
        srcDoc: PDDocument,
        srcPageIndex: Int,
        outDoc: PDDocument,
        cloner: PDFCloneUtility,
        copyBuf: ByteArray,
    ): CachedSourceForm {
        val srcPage = srcDoc.getPage(srcPageIndex)
        val cropBox = srcPage.cropBox ?: srcPage.mediaBox ?: PDRectangle.A4
        val llx = cropBox.lowerLeftX
        val lly = cropBox.lowerLeftY
        val urx = cropBox.upperRightX
        val ury = cropBox.upperRightY
        val rotation = ((srcPage.rotation % 360) + 360) % 360

        // Compute Form /Matrix normalizing cropBox + /Rotate into [0..visW, 0..visH]
        val normTransform = PdfVectorPathBuilder.computePdfBackgroundTransform(
            llx = llx,
            lly = lly,
            urx = urx,
            ury = ury,
            rotationDeg = rotation,
            outWidthPt = 1f,
            outHeightPt = 1f,
        )

        val formStream = outDoc.document.createCOSStream()
        formStream.setItem(COSName.TYPE, COSName.XOBJECT)
        formStream.setItem(COSName.SUBTYPE, COSName.FORM)
        formStream.setInt(COSName.FORMTYPE, 1)

        val bbox = COSArray().apply {
            add(COSFloat(llx))
            add(COSFloat(lly))
            add(COSFloat(urx))
            add(COSFloat(ury))
        }
        formStream.setItem(COSName.BBOX, bbox)

        val matrixArr = COSArray().apply {
            for (v in normTransform.formMatrix) {
                add(COSFloat(v))
            }
        }
        formStream.setItem(COSName.MATRIX, matrixArr)

        // Clone page /Resources via the SINGLE shared PDFCloneUtility so embedded fonts & images
        // shared across pages are deduplicated 100%!
        val srcResources = srcPage.resources
        if (srcResources != null && srcResources.cosObject != null) {
            val clonedRes = cloner.cloneForNewDocument(srcResources.cosObject)
            if (clonedRes != null) {
                formStream.setItem(COSName.RESOURCES, clonedRes)
            }
        }

        // Stream all concatenated page content streams into the compressed Form XObject
        formStream.createOutputStream(COSName.FLATE_DECODE).use { os ->
            srcPage.contents?.use { ins ->
                var n = ins.read(copyBuf)
                while (n > 0) {
                    os.write(copyBuf, 0, n)
                    n = ins.read(copyBuf)
                }
            }
        }

        return CachedSourceForm(
            formStream = formStream,
            llx = llx,
            lly = lly,
            urx = urx,
            ury = ury,
            rotationDeg = rotation,
        )
    }

    private fun createJpegImageStream(
        outDoc: PDDocument,
        img: PlacedJpegImage,
    ): COSStream {
        val stream = outDoc.document.createCOSStream()
        stream.setItem(COSName.TYPE, COSName.XOBJECT)
        stream.setItem(COSName.SUBTYPE, COSName.IMAGE)
        stream.setInt(COSName.WIDTH, img.imageWidthPx.coerceAtLeast(1))
        stream.setInt(COSName.HEIGHT, img.imageHeightPx.coerceAtLeast(1))
        stream.setItem(COSName.COLORSPACE, COSName.DEVICERGB)
        stream.setInt(COSName.BITS_PER_COMPONENT, 8)
        stream.setItem(COSName.FILTER, COSName.DCT_DECODE)
        stream.createRawOutputStream().use { os ->
            os.write(img.jpegBytes)
        }
        return stream
    }

    private fun createExtGStateDict(gsName: String): COSDictionary {
        val dict = COSDictionary()
        dict.setItem(COSName.TYPE, COSName.EXT_G_STATE)
        val bmName = COSName.getPDFName("BM")
        val caStroke = COSName.getPDFName("CA")
        val caFill = COSName.getPDFName("ca")
        when (gsName) {
            PdfVectorPathBuilder.GS_HIGHLIGHTER_LIGHT -> {
                dict.setItem(bmName, COSName.getPDFName("Multiply"))
                dict.setFloat(caStroke, 0.88f)
                dict.setFloat(caFill, 0.88f)
            }
            PdfVectorPathBuilder.GS_HIGHLIGHTER_DARK -> {
                dict.setItem(bmName, COSName.getPDFName("Multiply"))
                dict.setFloat(caStroke, 0.44f)
                dict.setFloat(caFill, 0.44f)
            }
            PdfVectorPathBuilder.GS_CHARCOAL -> {
                dict.setItem(bmName, COSName.getPDFName("Normal"))
                dict.setFloat(caStroke, 0.90f)
                dict.setFloat(caFill, 0.90f)
            }
            else -> {
                dict.setItem(bmName, COSName.getPDFName("Normal"))
                dict.setFloat(caStroke, 1.0f)
                dict.setFloat(caFill, 1.0f)
            }
        }
        return dict
    }
}
