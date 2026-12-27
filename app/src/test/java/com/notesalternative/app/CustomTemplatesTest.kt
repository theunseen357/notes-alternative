package com.notesalternative.app

import com.notesalternative.app.data.CustomTemplateStore
import com.notesalternative.app.data.NotebookArchiveCodec
import com.notesalternative.app.data.PdfBoxVectorExporter
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.PdfVectorPathBuilder
import com.notesalternative.app.pen.data.ShapeFactory
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class CustomTemplatesTest {

    @Test
    fun templateRefAndIndexSerialization_roundTripsCleanly() {
        assertFalse(CustomTemplateStore.isCustomTemplateRef(null))
        assertFalse(CustomTemplateStore.isCustomTemplateRef("lined"))
        assertFalse(CustomTemplateStore.isCustomTemplateRef("custom:"))
        assertTrue(CustomTemplateStore.isCustomTemplateRef("custom:lab01"))

        assertNull(CustomTemplateStore.parseCustomTemplateId("grid"))
        assertEquals("lab01", CustomTemplateStore.parseCustomTemplateId("custom:lab01"))

        assertEquals("medium_grid", CustomTemplateStore.toTemplateRef(PageTemplate.MEDIUM_GRID, null))
        assertEquals("custom:lab01", CustomTemplateStore.toTemplateRef(PageTemplate.BLANK, "lab01"))

        assertEquals("Lab Report 1", CustomTemplateStore.sanitizeTemplateName("  Lab | Report\n 1  "))
        assertEquals("Custom Template", CustomTemplateStore.sanitizeTemplateName("   "))

        val records = listOf(
            CustomTemplateStore.CustomTemplateRecord("tpl_a", "Semi-Log Bode", "tpl_a.pdf", isPdf = true, createdAt = 1234L),
            CustomTemplateStore.CustomTemplateRecord("tpl_b", "Lab | Header", "tpl_b.png", isPdf = false, createdAt = 5678L),
        )
        val raw = CustomTemplateStore.serializeIndex(records)
        val parsed = CustomTemplateStore.parseIndex(raw)
        assertEquals(2, parsed.size)
        assertEquals("tpl_a", parsed[0].id)
        assertEquals("Semi-Log Bode", parsed[0].name)
        assertTrue(parsed[0].isPdf)
        assertEquals(1234L, parsed[0].createdAt)

        assertEquals("tpl_b", parsed[1].id)
        assertEquals("Lab Header", parsed[1].name)
        assertFalse(parsed[1].isPdf)
        assertEquals("tpl_b.png", parsed[1].fileName)
    }

    @Test
    fun notebookArchiveCodec_embedsAndRestoresCustomTemplates() {
        val pdfTemplateBytes = "%PDF-1.4\n%fake-vector-template\n".toByteArray(StandardCharsets.US_ASCII)
        val imgTemplateBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)

        val bundle = NotebookArchiveCodec.NotebookBundle(
            id = "nb-custom-tpl",
            title = "EE Lab 4",
            folderName = "University/EE",
            defaultTemplate = PageTemplate.BLANK,
            createdAt = 1000L,
            updatedAt = 2000L,
            pages = listOf(
                NotebookArchiveCodec.PageBundle(
                    id = "pg-1",
                    pageIndex = 0,
                    template = PageTemplate.BLANK,
                    pdfPageIndex = -1,
                    widthPx = 1754,
                    heightPx = 2480,
                    updatedAt = 2000L,
                    shapesBlob = ByteArray(0),
                    customTemplateId = "bode_pdf",
                ),
                NotebookArchiveCodec.PageBundle(
                    id = "pg-2",
                    pageIndex = 1,
                    template = PageTemplate.BLANK,
                    pdfPageIndex = -1,
                    widthPx = 1754,
                    heightPx = 2480,
                    updatedAt = 2000L,
                    shapesBlob = ByteArray(0),
                    customTemplateId = "smith_png",
                ),
            ),
            images = emptyList(),
            pdfBytes = null,
            defaultCustomTemplateId = "bode_pdf",
            customTemplates = listOf(
                NotebookArchiveCodec.CustomTemplateBundle("bode_pdf", "Bode Paper", "bode_pdf.pdf", isPdf = true, fileBytes = pdfTemplateBytes),
                NotebookArchiveCodec.CustomTemplateBundle("smith_png", "Smith Chart", "smith_png.png", isPdf = false, fileBytes = imgTemplateBytes),
            ),
        )

        val baos = ByteArrayOutputStream()
        NotebookArchiveCodec.writeArchive(bundle, baos)
        val restored = NotebookArchiveCodec.readArchive(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(restored)
        assertEquals("bode_pdf", restored!!.defaultCustomTemplateId)
        assertEquals(2, restored.pages.size)
        assertEquals("bode_pdf", restored.pages[0].customTemplateId)
        assertEquals("smith_png", restored.pages[1].customTemplateId)
        assertEquals(2, restored.customTemplates.size)

        val byId = restored.customTemplates.associateBy { it.id }
        assertTrue(byId["bode_pdf"]!!.isPdf)
        assertEquals("Bode Paper", byId["bode_pdf"]!!.name)
        assertArrayEquals(pdfTemplateBytes, byId["bode_pdf"]!!.fileBytes)
        assertFalse(byId["smith_png"]!!.isPdf)
        assertArrayEquals(imgTemplateBytes, byId["smith_png"]!!.fileBytes)
    }

    @Test
    fun pdfBoxVectorExporter_embedsCustomPdfTemplateAsDeduplicatedVectorForm() {
        val tempDir = Files.createTempDirectory("v055_custom_pdf_tpl").toFile()
        try {
            val tplPdf = File(tempDir, "bode_template.pdf")
            PDDocument().use { doc ->
                val p = PDPage(PDRectangle.A4)
                doc.addPage(p)
                PDPageContentStream(doc, p).use { cs ->
                    cs.setLineWidth(1.0f)
                    cs.addRect(36f, 36f, 523f, 770f)
                    cs.moveTo(36f, 420f)
                    cs.lineTo(559f, 420f)
                    cs.stroke()
                }
                doc.save(tplPdf)
            }

            val stroke = PdfVectorPathBuilder.VectorStroke(
                shapeType = ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
                argbColor = 0xFF000000.toInt(),
                strokeWidthPx = 4f,
                isDashed = false,
                points = listOf(
                    PdfVectorPathBuilder.VectorPoint(200f, 300f),
                    PdfVectorPathBuilder.VectorPoint(900f, 500f),
                ),
            )

            val outBytes = ByteArrayOutputStream()
            PdfBoxVectorExporter.exportPdfBackedNotebook(
                sourcePdfFile = null,
                totalPages = 3,
                outputStream = outBytes,
            ) { _ ->
                PdfBoxVectorExporter.PageExportSpec(
                    pageWidthPx = 1754,
                    pageHeightPx = 2480,
                    pageWidthPt = 595.28f,
                    pageHeightPt = 841.89f,
                    template = null,
                    pdfPageIndex = -1,
                    strokes = listOf(stroke),
                    images = emptyList(),
                    tapes = emptyList(),
                    customTemplatePdfFile = tplPdf,
                )
            }

            val exported = outBytes.toByteArray()
            val ascii = String(exported, StandardCharsets.ISO_8859_1)
            assertFalse("Vector custom PDF template must not rasterize to JPEG", ascii.contains("/DCTDecode"))
            // Reusable /Form XObject must be emitted ONCE across all 3 pages!
            val formOccurrences = Regex("/Subtype /Form").findAll(ascii).count()
            assertEquals("Custom PDF template Form XObject should be deduplicated once across all pages", 1, formOccurrences)

            PDDocument.load(ByteArrayInputStream(exported)).use { doc ->
                assertEquals(3, doc.numberOfPages)
                for (i in 0 until 3) {
                    val form = doc.getPage(i).resources.getXObject(COSName.getPDFName("BgPdf")) as? PDFormXObject
                    assertNotNull("Page $i should reference /BgPdf Form XObject", form)
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
