package com.notesalternative.app.data

import com.notesalternative.app.model.PdfVectorPathBuilder
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.Deflater

/**
 * Constant-RAM, zero-dependency ISO PDF 1.4 streaming writer supporting BOTH:
 *  - **True Vector Pages** (`addVectorPage`): FlateDecode-compressed vector paths, templates,
 *    shared `/ExtGState` blend modes (`/BM /Multiply` for vibrant highlighters), and embedded
 *    JPEG/PNG image XObjects — razor-sharp at arbitrary zoom (1000%+) and tiny file size!
 *  - **Raster JPEG Pages** (`addJpegPage`): fallback for unparseable PDFs or multi-PDF merge.
 *
 * Unlike Android's `PdfDocument`, every page is streamed straight to the underlying [OutputStream]
 * as soon as it is encoded, keeping only ~24 bytes of `xref` metadata per page in RAM (~4 KB
 * even for 150-page engineering notebooks).
 */
class StreamingPdfWriter(outputStream: OutputStream) : Closeable {

    data class EmbeddedJpegImage(
        val resourceName: String,
        val widthPx: Int,
        val heightPx: Int,
        val jpegBytes: ByteArray,
    )

    data class BookmarkItem(
        val title: String,
        val targetPageIndex: Int,
    )

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten += 1L
        }

        override fun write(b: ByteArray) {
            delegate.write(b)
            bytesWritten += b.size.toLong()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len.toLong()
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.close()
        }
    }

    private val out = CountingOutputStream(BufferedOutputStream(outputStream, 64 * 1024))
    private val xrefOffsets = HashMap<Int, Long>()
    private val pageObjectIds = ArrayList<Int>()
    private val sharedExtGStateObjIds = LinkedHashMap<String, Int>()
    private var nextObjectId: Int = 3 // 1 = Catalog, 2 = Pages
    private var finished: Boolean = false

    init {
        writeAscii("%PDF-1.4\n")
        // Standard 4 high-bit binary comment bytes per PDF 1.4 spec (Section 3.4.1)
        out.write(byteArrayOf(0x25, 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 0x0A))
    }

    val pageCount: Int
        get() = pageObjectIds.size

    /**
     * Streams a razor-sharp FlateDecode-compressed vector page (templates, strokes, highlighters,
     * study tapes, and any embedded placed images) straight to disk and immediately releases memory.
     */
    fun addVectorPage(
        pageWidthPt: Float,
        pageHeightPt: Float,
        contentStreamBytes: ByteArray,
        usedExtGStates: Set<String> = emptySet(),
        embeddedImages: List<EmbeddedJpegImage> = emptyList(),
    ) {
        check(!finished) { "StreamingPdfWriter already finished" }
        val safeW = pageWidthPt.coerceAtLeast(1f)
        val safeH = pageHeightPt.coerceAtLeast(1f)

        // 1. Lazily emit any shared /ExtGState objects once across the entire PDF
        val gsEntries = StringBuilder()
        for (gsName in usedExtGStates) {
            val gsObjId = getOrEmitExtGState(gsName)
            gsEntries.append('/').append(gsName).append(' ').append(gsObjId).append(" 0 R ")
        }

        // 2. Emit any embedded placed JPEG images for this page
        val imgEntries = StringBuilder()
        for (img in embeddedImages) {
            val imgObjId = nextObjectId++
            xrefOffsets[imgObjId] = out.bytesWritten
            writeAscii(
                "$imgObjId 0 obj\n" +
                    "<< /Type /XObject /Subtype /Image /Width ${img.widthPx.coerceAtLeast(1)} " +
                    "/Height ${img.heightPx.coerceAtLeast(1)} /ColorSpace /DeviceRGB " +
                    "/BitsPerComponent 8 /Filter /DCTDecode /Length ${img.jpegBytes.size} >>\n" +
                    "stream\n",
            )
            out.write(img.jpegBytes)
            writeAscii("\nendstream\nendobj\n")
            imgEntries.append('/').append(img.resourceName).append(' ').append(imgObjId).append(" 0 R ")
        }

        // 3. Compress & emit the vector content stream (/Filter /FlateDecode)
        val compressed = deflate(contentStreamBytes)
        val contentObjId = nextObjectId++
        xrefOffsets[contentObjId] = out.bytesWritten
        writeAscii(
            "$contentObjId 0 obj\n" +
                "<< /Filter /FlateDecode /Length ${compressed.size} >>\n" +
                "stream\n",
        )
        out.write(compressed)
        writeAscii("\nendstream\nendobj\n")

        // 4. Emit the /Page dictionary
        val pageObjId = nextObjectId++
        xrefOffsets[pageObjId] = out.bytesWritten
        val resParts = StringBuilder("/ProcSet [/PDF /ImageC] ")
        if (gsEntries.isNotEmpty()) {
            resParts.append("/ExtGState << ").append(gsEntries).append(">> ")
        }
        if (imgEntries.isNotEmpty()) {
            resParts.append("/XObject << ").append(imgEntries).append(">> ")
        }
        val wStr = formatBoxCoord(safeW)
        val hStr = formatBoxCoord(safeH)
        writeAscii(
            "$pageObjId 0 obj\n" +
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $wStr $hStr] " +
                "/Resources << $resParts>> /Contents $contentObjId 0 R >>\n" +
                "endobj\n",
        )
        pageObjectIds += pageObjId
    }

    /**
     * Streams a single full-bleed JPEG page straight to the output stream and immediately
     * releases all references to [jpegBytes].
     */
    fun addJpegPage(
        pageWidthPt: Int,
        pageHeightPt: Int,
        imageWidthPx: Int,
        imageHeightPx: Int,
        jpegBytes: ByteArray,
    ) {
        check(!finished) { "StreamingPdfWriter already finished" }
        val safeW = pageWidthPt.coerceAtLeast(1)
        val safeH = pageHeightPt.coerceAtLeast(1)
        val safeImgW = imageWidthPx.coerceAtLeast(1)
        val safeImgH = imageHeightPx.coerceAtLeast(1)

        val pageObjId = nextObjectId++
        val imageObjId = nextObjectId++
        val contentObjId = nextObjectId++

        // 1. Image XObject (raw JPEG /DCTDecode stream)
        xrefOffsets[imageObjId] = out.bytesWritten
        writeAscii(
            "$imageObjId 0 obj\n" +
                "<< /Type /XObject /Subtype /Image /Width $safeImgW /Height $safeImgH " +
                "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpegBytes.size} >>\n" +
                "stream\n",
        )
        out.write(jpegBytes)
        writeAscii("\nendstream\nendobj\n")

        // 2. Page content stream placing /Im0 across full MediaBox
        val contentBytes = "q $safeW 0 0 $safeH 0 0 cm /Im0 Do Q\n".toByteArray(StandardCharsets.US_ASCII)
        xrefOffsets[contentObjId] = out.bytesWritten
        writeAscii(
            "$contentObjId 0 obj\n" +
                "<< /Length ${contentBytes.size} >>\n" +
                "stream\n",
        )
        out.write(contentBytes)
        writeAscii("endstream\nendobj\n")

        // 3. Page dictionary
        xrefOffsets[pageObjId] = out.bytesWritten
        writeAscii(
            "$pageObjId 0 obj\n" +
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $safeW $safeH] " +
                "/Resources << /ProcSet [/PDF /ImageC] /XObject << /Im0 $imageObjId 0 R >> >> " +
                "/Contents $contentObjId 0 R >>\n" +
                "endobj\n",
        )
        pageObjectIds += pageObjId
    }

    /**
     * Adds an empty white page (used as fallback if a notebook has 0 pages or missing source page).
     */
    fun addBlankPage(pageWidthPt: Int = 595, pageHeightPt: Int = 842) {
        check(!finished) { "StreamingPdfWriter already finished" }
        val safeW = pageWidthPt.coerceAtLeast(1)
        val safeH = pageHeightPt.coerceAtLeast(1)
        val pageObjId = nextObjectId++
        xrefOffsets[pageObjId] = out.bytesWritten
        writeAscii(
            "$pageObjId 0 obj\n" +
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $safeW $safeH] /Resources << >> >>\n" +
                "endobj\n",
        )
        pageObjectIds += pageObjId
    }

    /**
     * Finalizes the PDF by writing optional `/Outlines` (clickable PDF bookmarks with UTF-16BE
     * Hebrew/Unicode support), `/Pages`, `/Catalog`, the exact byte-offset `xref` table,
     * `trailer`, `startxref`, and `%%EOF`, then flushes the underlying stream.
     */
    fun finish(bookmarks: List<BookmarkItem> = emptyList()) {
        if (finished) return
        if (pageObjectIds.isEmpty()) {
            addBlankPage()
        }
        finished = true

        // Optional ISO 32000-1 /Outlines (PDF Bookmarks) with UTF-16BE Unicode/Hebrew titles
        val validBookmarks = bookmarks.filter {
            it.title.isNotBlank() && it.targetPageIndex in pageObjectIds.indices
        }
        var outlinesRootObjId: Int? = null
        if (validBookmarks.isNotEmpty()) {
            val rootId = nextObjectId++
            outlinesRootObjId = rootId
            val itemIds = IntArray(validBookmarks.size) { nextObjectId++ }
            xrefOffsets[rootId] = out.bytesWritten
            writeAscii(
                "$rootId 0 obj\n" +
                    "<< /Type /Outlines /First ${itemIds.first()} 0 R /Last ${itemIds.last()} 0 R /Count ${validBookmarks.size} >>\n" +
                    "endobj\n",
            )
            for (i in validBookmarks.indices) {
                val bm = validBookmarks[i]
                val objId = itemIds[i]
                val pageObjId = pageObjectIds[bm.targetPageIndex]
                val hexTitle = encodePdfUtf16BeHex(bm.title.trim().take(160))
                val prevPart = if (i > 0) " /Prev ${itemIds[i - 1]} 0 R" else ""
                val nextPart = if (i < validBookmarks.lastIndex) " /Next ${itemIds[i + 1]} 0 R" else ""
                xrefOffsets[objId] = out.bytesWritten
                writeAscii(
                    "$objId 0 obj\n" +
                        "<< /Title <$hexTitle> /Parent $rootId 0 R$prevPart$nextPart /Dest [$pageObjId 0 R /Fit] >>\n" +
                        "endobj\n",
                )
            }
        }

        // Object 2: /Pages tree
        xrefOffsets[2] = out.bytesWritten
        val kids = pageObjectIds.joinToString(" ") { "$it 0 R" }
        writeAscii(
            "2 0 obj\n" +
                "<< /Type /Pages /Kids [$kids] /Count ${pageObjectIds.size} >>\n" +
                "endobj\n",
        )

        // Object 1: /Catalog root
        xrefOffsets[1] = out.bytesWritten
        val outlinesRef = if (outlinesRootObjId != null) {
            " /Outlines $outlinesRootObjId 0 R /PageMode /UseOutlines"
        } else {
            ""
        }
        writeAscii(
            "1 0 obj\n" +
                "<< /Type /Catalog /Pages 2 0 R$outlinesRef >>\n" +
                "endobj\n",
        )

        // Cross-reference table (each entry strictly 20 bytes per ISO 32000-1)
        val totalObjects = nextObjectId
        val xrefStart = out.bytesWritten
        writeAscii("xref\n0 $totalObjects\n")
        writeAscii("0000000000 65535 f \n")
        for (objId in 1 until totalObjects) {
            val offset = xrefOffsets[objId] ?: 0L
            writeAscii(String.format(Locale.US, "%010d 00000 n \n", offset))
        }

        writeAscii(
            "trailer\n" +
                "<< /Size $totalObjects /Root 1 0 R >>\n" +
                "startxref\n" +
                "$xrefStart\n" +
                "%%EOF\n",
        )
        out.flush()
    }

    private fun encodePdfUtf16BeHex(text: String): String {
        val bytes = text.toByteArray(StandardCharsets.UTF_16BE)
        val sb = StringBuilder(4 + bytes.size * 2)
        sb.append("FEFF")
        val hex = "0123456789ABCDEF"
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(hex[v ushr 4])
            sb.append(hex[v and 0x0F])
        }
        return sb.toString()
    }

    override fun close() {
        out.flush()
    }

    private fun getOrEmitExtGState(gsName: String): Int {
        sharedExtGStateObjIds[gsName]?.let { return it }
        val dictBody = when (gsName) {
            PdfVectorPathBuilder.GS_HIGHLIGHTER_LIGHT -> "/Type /ExtGState /BM /Multiply /CA 0.88 /ca 0.88"
            PdfVectorPathBuilder.GS_HIGHLIGHTER_DARK -> "/Type /ExtGState /BM /Multiply /CA 0.44 /ca 0.44"
            PdfVectorPathBuilder.GS_CHARCOAL -> "/Type /ExtGState /BM /Normal /CA 0.90 /ca 0.90"
            else -> "/Type /ExtGState /BM /Normal /CA 1 /ca 1"
        }
        val objId = nextObjectId++
        xrefOffsets[objId] = out.bytesWritten
        writeAscii("$objId 0 obj\n<< $dictBody >>\nendobj\n")
        sharedExtGStateObjIds[gsName] = objId
        return objId
    }

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        val baos = ByteArrayOutputStream((input.size / 3).coerceAtLeast(256))
        try {
            deflater.setInput(input)
            deflater.finish()
            val buf = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) baos.write(buf, 0, n) else break
            }
            return baos.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun formatBoxCoord(value: Float): String {
        val sb = StringBuilder(10)
        PdfVectorPathBuilder.appendNum(sb, value)
        return sb.toString()
    }

    private fun writeAscii(text: String) {
        out.write(text.toByteArray(StandardCharsets.US_ASCII))
    }
}
