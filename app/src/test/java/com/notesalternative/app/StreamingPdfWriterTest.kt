package com.notesalternative.app

import com.notesalternative.app.data.StreamingPdfWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class StreamingPdfWriterTest {

    @Test
    fun writesSpecValidIsoPdf14WithExactXrefOffsetsForMultiPageNotebook() {
        val pageCount = 150
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 0xFF.toByte(), 0xD9.toByte())
        val baos = ByteArrayOutputStream()
        StreamingPdfWriter(baos).use { writer ->
            for (i in 0 until pageCount) {
                writer.addJpegPage(
                    pageWidthPt = 595,
                    pageHeightPt = 842,
                    imageWidthPx = 1240,
                    imageHeightPx = 1754,
                    jpegBytes = fakeJpeg,
                )
            }
            assertEquals(pageCount, writer.pageCount)
            writer.finish()
        }

        val pdfBytes = baos.toByteArray()
        val text = String(pdfBytes, StandardCharsets.ISO_8859_1)

        assertTrue("Missing %PDF-1.4 header", text.startsWith("%PDF-1.4\n"))
        assertTrue("Missing %%EOF footer", text.endsWith("%%EOF\n"))
        assertTrue("Missing /Count 150", text.contains("/Count $pageCount >>"))
        assertTrue("Missing /Filter /DCTDecode", text.contains("/Filter /DCTDecode"))
        assertTrue("Missing A4 MediaBox", text.contains("/MediaBox [0 0 595 842]"))

        // Verify startxref points to the exact byte offset of "xref\n"
        val startXrefMatch = Regex("startxref\\n(\\d+)\\n%%EOF\\n$").find(text)
        assertTrue("Missing startxref block", startXrefMatch != null)
        val xrefOffset = startXrefMatch!!.groupValues[1].toInt()
        assertEquals("xref\n", text.substring(xrefOffset, xrefOffset + 5))

        // Verify EVERY object offset in the xref table points to the exact "<objId> 0 obj\n" header!
        val expectedObjects = 2 + pageCount * 3 + 1 // 0 + Catalog + Pages + 3 per page
        val xrefBlock = text.substring(xrefOffset)
        val lines = xrefBlock.lines()
        assertEquals("xref", lines[0])
        assertEquals("0 $expectedObjects", lines[1])
        assertEquals("0000000000 65535 f ", lines[2])

        for (objId in 1 until expectedObjects) {
            val line = lines[2 + objId]
            assertEquals("xref entry must be 19 chars before newline", 19, line.length)
            assertTrue("Expected in-use marker on obj $objId", line.endsWith(" 00000 n "))
            val byteOffset = line.substring(0, 10).toInt()
            val expectedHeader = "$objId 0 obj\n"
            assertEquals(
                "Bad xref offset for obj $objId",
                expectedHeader,
                text.substring(byteOffset, byteOffset + expectedHeader.length),
            )
        }
    }

    @Test
    fun fallsBackToSingleBlankA4PageWhenNoPagesAdded() {
        val baos = ByteArrayOutputStream()
        StreamingPdfWriter(baos).use { writer ->
            writer.finish()
            assertEquals(1, writer.pageCount)
        }
        val text = String(baos.toByteArray(), StandardCharsets.ISO_8859_1)
        assertTrue(text.startsWith("%PDF-1.4\n"))
        assertTrue(text.contains("/Count 1 >>"))
        assertTrue(text.contains("/MediaBox [0 0 595 842]"))
        assertTrue(text.endsWith("%%EOF\n"))
    }
}
