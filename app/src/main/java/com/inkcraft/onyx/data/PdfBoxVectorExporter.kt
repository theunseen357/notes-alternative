package com.inkcraft.onyx.data

import com.inkcraft.onyx.model.PageTemplate
import com.inkcraft.onyx.model.PdfVectorPathBuilder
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
import java.io.File
import java.io.OutputStream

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
     * [loadPageSpec] (keeping only one page's strokes/images in memory at a time).
     */
    fun exportPdfBackedNotebook(
        sourcePdfFile: File,
        totalPages: Int,
        outputStream: OutputStream,
        simplificationPt: Float = 0.16f,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((donePages: Int, totalPages: Int) -> Unit)? = null,
        loadPageSpec: (pagePosition: Int) -> PageExportSpec,
    ) {
        val safeTotal = totalPages.coerceAtLeast(0)
        val srcMem = MemoryUsageSetting.setupMixed(MAX_MAIN_MEMORY_BYTES)
        val outMem = MemoryUsageSetting.setupMixed(MAX_MAIN_MEMORY_BYTES)

        PDDocument.load(sourcePdfFile, "", srcMem).use { srcDoc ->
            // Strip owner-only copy/print restrictions so cloned pages can be saved cleanly
            if (srcDoc.isEncrypted) {
                srcDoc.isAllSecurityToBeRemoved = true
            }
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

                    // 1. Background PDF page imported as a reusable vector Form XObject (deduplicating fonts!)
                    var bgFormName: String? = null
                    var bgTransform: PdfVectorPathBuilder.PdfBackgroundTransform? = null
                    if (spec.pdfPageIndex in 0 until srcDoc.numberOfPages) {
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
                if (isCancelled?.invoke() == true) {
                    throw NoteExporter.ExportCancelledException()
                }
                outDoc.save(outputStream)
                outputStream.flush()
            }
        }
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
