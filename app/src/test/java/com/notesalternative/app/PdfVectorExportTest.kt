package com.notesalternative.app

import com.notesalternative.app.data.PdfBoxVectorExporter
import com.notesalternative.app.data.StreamingPdfWriter
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.PdfVectorPathBuilder
import com.notesalternative.app.model.PdfVectorPathBuilder.VectorPoint
import com.notesalternative.app.model.PdfVectorPathBuilder.VectorStroke
import com.notesalternative.app.model.PdfVectorPathBuilder.VectorTape
import com.notesalternative.app.pen.data.ShapeFactory
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class PdfVectorExportTest {

    private fun applyMatrix(m: FloatArray, x: Float, y: Float): Pair<Float, Float> {
        return (m[0] * x + m[2] * y + m[4]) to (m[1] * x + m[3] * y + m[5])
    }

    @Test
    fun backgroundTransformHandlesAllFourRotationsAndOffsetCropBox() {
        val llx = 36f
        val lly = 54f
        val urx = 576f // width = 540
        val ury = 756f // height = 702

        val corners = listOf(llx to lly, urx to lly, urx to ury, llx to ury)
        for (rot in listOf(0, 90, 180, 270)) {
            val tf = PdfVectorPathBuilder.computePdfBackgroundTransform(
                llx = llx,
                lly = lly,
                urx = urx,
                ury = ury,
                rotationDeg = rot,
                outWidthPt = 595f,
                outHeightPt = 841.3f,
            )
            val expectedW = if (rot == 90 || rot == 270) 702f else 540f
            val expectedH = if (rot == 90 || rot == 270) 540f else 702f
            assertEquals("rot=$rot visW", expectedW, tf.visWidthPt, 0.01f)
            assertEquals("rot=$rot visH", expectedH, tf.visHeightPt, 0.01f)

            // Determinant must be +1 (pure rotation, zero mirroring)
            val det = tf.formMatrix[0] * tf.formMatrix[3] - tf.formMatrix[1] * tf.formMatrix[2]
            assertEquals("rot=$rot det", 1f, det, 0.001f)

            // Every cropBox corner must land cleanly inside [0..visW, 0..visH] and span all 4 edges
            val mapped = corners.map { (cx, cy) -> applyMatrix(tf.formMatrix, cx, cy) }
            assertEquals("rot=$rot minX", 0f, mapped.minOf { it.first }, 0.01f)
            assertEquals("rot=$rot maxX", expectedW, mapped.maxOf { it.first }, 0.01f)
            assertEquals("rot=$rot minY", 0f, mapped.minOf { it.second }, 0.01f)
            assertEquals("rot=$rot maxY", expectedH, mapped.maxOf { it.second }, 0.01f)

            // Centered aspect-fit inside 595 x 841.3
            assertTrue("rot=$rot dx >= 0", tf.dxPt >= -0.01f)
            assertTrue("rot=$rot dy >= 0", tf.dyPt >= -0.01f)
            assertTrue("rot=$rot fits width", tf.dxPt * 2f + tf.visWidthPt * tf.fitScale <= 595.05f)
            assertTrue("rot=$rot fits height", tf.dyPt * 2f + tf.visHeightPt * tf.fitScale <= 841.35f)
        }
    }

    @Test
    fun buildsVectorCommandsForAllPensTemplatesHighlightersDashedAndTapes() {
        // Cursive smooth pencil stroke (many points along sine curve)
        val cursivePts = (0..80).map { i ->
            VectorPoint(200f + i * 8f, 400f + sin(i * 0.25f) * 60f, 0.5f)
        }
        // Snapped sharp rectangle
        val rectPts = listOf(
            VectorPoint(300f, 600f, 0.5f),
            VectorPoint(900f, 600f, 0.5f),
            VectorPoint(900f, 950f, 0.5f),
            VectorPoint(300f, 950f, 0.5f),
            VectorPoint(300f, 600f, 0.5f),
        )
        // Pressure-varying Fountain pen stroke (raw 0..4096 Go 10.3 pressure)
        val fountainPts = (0..40).map { i ->
            val p = 400f + (sin(i * 0.15f) + 1f) * 1800f
            VectorPoint(150f + i * 18f, 1100f + cos(i * 0.2f) * 40f, p)
        }
        // Bright yellow highlighter & dark blue highlighter
        val yellowHlPts = listOf(VectorPoint(100f, 200f), VectorPoint(1200f, 200f))
        val blueHlPts = listOf(VectorPoint(100f, 280f), VectorPoint(1200f, 280f))
        // Dashed line
        val dashedPts = listOf(VectorPoint(100f, 1400f), VectorPoint(1500f, 1400f))
        // Charcoal stroke
        val charcoalPts = (0..25).map { i ->
            VectorPoint(200f + i * 20f, 1600f + i * 2f, 0.2f + (i % 10) * 0.08f)
        }

        val strokes = listOf(
            VectorStroke(ShapeFactory.SHAPE_MARKER_SCRIBBLE, 0xFFFFEB3B.toInt(), 36f, false, yellowHlPts),
            VectorStroke(ShapeFactory.SHAPE_MARKER_SCRIBBLE, 0xFF0D47A1.toInt(), 36f, false, blueHlPts),
            VectorStroke(ShapeFactory.SHAPE_PENCIL_SCRIBBLE, 0xFF000000.toInt(), 4.2f, false, cursivePts),
            VectorStroke(ShapeFactory.SHAPE_PENCIL_SCRIBBLE, 0xFF000000.toInt(), 4.2f, false, rectPts),
            VectorStroke(ShapeFactory.SHAPE_BRUSH_SCRIBBLE, 0xFF000000.toInt(), 6.0f, false, fountainPts),
            VectorStroke(ShapeFactory.SHAPE_PENCIL_SCRIBBLE, 0xFFE53935.toInt(), 4.0f, true, dashedPts),
            VectorStroke(ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE, 0xFF404040.toInt(), 7.0f, false, charcoalPts),
        )
        val tapes = listOf(
            VectorTape(400f, 1800f, 300f, 90f, revealed = false),
            VectorTape(800f, 1800f, 300f, 90f, revealed = true),
        )

        val built = PdfVectorPathBuilder.buildPageContentStream(
            pageWidthPx = 1754,
            pageHeightPx = 2480,
            pageWidthPt = 595f,
            pageHeightPt = 841.3f,
            template = PageTemplate.MEDIUM_GRID,
            strokes = strokes,
            tapes = tapes,
            simplificationPt = 0.16f,
        )
        val content = String(built.bytes, StandardCharsets.US_ASCII)

        assertTrue("Expected bright highlighter ExtGState", PdfVectorPathBuilder.GS_HIGHLIGHTER_LIGHT in built.usedExtGStates)
        assertTrue("Expected dark highlighter ExtGState", PdfVectorPathBuilder.GS_HIGHLIGHTER_DARK in built.usedExtGStates)
        assertTrue("Expected charcoal ExtGState", PdfVectorPathBuilder.GS_CHARCOAL in built.usedExtGStates)
        assertTrue("Expected normal ExtGState reset", PdfVectorPathBuilder.GS_NORMAL in built.usedExtGStates)
        assertTrue("Expected cubic Bezier curves for cursive handwriting", content.contains(" c\n"))
        assertTrue("Expected filled ribbon contour for pressure-varying fountain pen", content.contains("h f\n"))
        assertTrue("Expected dashed pattern operator", content.contains("] 0 d\n"))
        assertTrue("Expected clipped study tape hatch", content.contains(" re W n\n"))
        // Only the covered tape at x=400*0.339=135.7 should be drawn; revealed tape at x=800*0.339=271.4 omitted
        assertTrue("Expected covered tape fill", content.contains("0.29 0.29 0.29 rg"))
        assertFalse("Revealed tape must not draw at x=271.4", content.contains("271.4 "))
    }

    @Test
    fun rdpSimplificationHandlesHugeStrokeWithoutStackOverflowAndReducesPoints() {
        val raw = (0 until 6000).map { i ->
            PdfVectorPathBuilder.Pt2(i * 0.1f, sin(i * 0.02f) * 20f)
        }
        val simplified = PdfVectorPathBuilder.simplifyPolyline(raw, 0.16f)
        assertTrue("Expected drastic point reduction from 6000 -> < 500, got ${simplified.size}", simplified.size < 500)
        assertEquals(raw.first(), simplified.first())
        assertEquals(raw.last(), simplified.last())
    }

    @Test
    fun streamingWriterProducesCompactSpecValidMultiPageVectorPdfParseableByPdfBox() {
        val pageCount = 50
        val sampleStroke = VectorStroke(
            shapeType = ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
            argbColor = 0xFF000000.toInt(),
            strokeWidthPx = 4.0f,
            isDashed = false,
            points = (0..60).map { i -> VectorPoint(120f + i * 20f, 300f + sin(i * 0.3f) * 80f) },
        )
        val hlStroke = VectorStroke(
            shapeType = ShapeFactory.SHAPE_MARKER_SCRIBBLE,
            argbColor = 0xFFFFEB3B.toInt(),
            strokeWidthPx = 30f,
            isDashed = false,
            points = listOf(VectorPoint(120f, 300f), VectorPoint(1320f, 300f)),
        )
        val built = PdfVectorPathBuilder.buildPageContentStream(
            pageWidthPx = 1754,
            pageHeightPx = 2480,
            pageWidthPt = 595f,
            pageHeightPt = 841.3f,
            template = PageTemplate.MEDIUM_GRID,
            strokes = listOf(hlStroke, sampleStroke),
        )

        val baos = ByteArrayOutputStream()
        StreamingPdfWriter(baos).use { writer ->
            repeat(pageCount) {
                writer.addVectorPage(
                    pageWidthPt = 595f,
                    pageHeightPt = 841.3f,
                    contentStreamBytes = built.bytes,
                    usedExtGStates = built.usedExtGStates,
                )
            }
            writer.finish()
        }

        val pdfBytes = baos.toByteArray()
        // 50 vector pages with grid + strokes + highlighter should be TINY (< 120 KB vs ~14 MB raster!)
        assertTrue(
            "Expected 50 vector pages < 120 KB, got ${pdfBytes.size} bytes",
            pdfBytes.size < 120 * 1024,
        )

        // Verify valid xref & round-trip parsing via PDFBox
        val ascii = String(pdfBytes, StandardCharsets.ISO_8859_1)
        val gsCount = Regex("/BM /Multiply").findAll(ascii).count()
        assertEquals("Shared /ExtGState should be emitted ONCE across all 50 pages", 1, gsCount)

        PDDocument.load(pdfBytes).use { doc ->
            assertEquals(pageCount, doc.numberOfPages)
            val firstPage = doc.getPage(0)
            assertEquals(595f, firstPage.mediaBox.width, 0.2f)
            assertEquals(841.3f, firstPage.mediaBox.height, 0.2f)
            assertNotNull(firstPage.resources.getExtGState(COSName.getPDFName(PdfVectorPathBuilder.GS_HIGHLIGHTER_LIGHT)))
        }
    }

    @Test
    fun pdfBoxVectorExporterPreservesSourceVectorPagesAndAppendsInsertedGridPage() {
        // 1. Create a real 2-page source PDF (page 0: US Letter 612x792, page 1: rotated 90 deg)
        val srcFile = File.createTempFile("inkcraft_vec_src_", ".pdf")
        try {
            PDDocument().use { src ->
                val p0 = PDPage(PDRectangle.LETTER)
                PDPageContentStream(src, p0).use { cs ->
                    cs.setLineWidth(1.5f)
                    cs.moveTo(72f, 700f)
                    cs.lineTo(540f, 700f)
                    cs.stroke()
                }
                src.addPage(p0)

                val p1 = PDPage(PDRectangle(0f, 0f, 595f, 842f))
                p1.rotation = 90
                PDPageContentStream(src, p1).use { cs ->
                    cs.addRect(50f, 50f, 400f, 600f)
                    cs.stroke()
                }
                src.addPage(p1)
                src.save(srcFile)
            }

            // 2. Export 3 notebook pages: PDF page 0 + PDF page 1 + inserted Grid page (-1)
            val stroke = VectorStroke(
                shapeType = ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
                argbColor = 0xFF0D47A1.toInt(),
                strokeWidthPx = 4.5f,
                isDashed = false,
                points = listOf(VectorPoint(150f, 300f), VectorPoint(800f, 500f), VectorPoint(1400f, 450f)),
            )
            val hl = VectorStroke(
                shapeType = ShapeFactory.SHAPE_MARKER_SCRIBBLE,
                argbColor = 0xFFFFEB3B.toInt(),
                strokeWidthPx = 32f,
                isDashed = false,
                points = listOf(VectorPoint(100f, 200f), VectorPoint(1200f, 200f)),
            )

            val outBytes = ByteArrayOutputStream()
            var lastDone = 0
            PdfBoxVectorExporter.exportPdfBackedNotebook(
                sourcePdfFile = srcFile,
                totalPages = 3,
                outputStream = outBytes,
                onProgress = { done, _ -> lastDone = done },
            ) { pos ->
                PdfBoxVectorExporter.PageExportSpec(
                    pageWidthPx = 1754,
                    pageHeightPx = 2480,
                    pageWidthPt = 595f,
                    pageHeightPt = 841.3f,
                    template = if (pos == 2) PageTemplate.MEDIUM_GRID else PageTemplate.BLANK,
                    pdfPageIndex = if (pos < 2) pos else -1,
                    strokes = listOf(hl, stroke),
                    images = emptyList(),
                    tapes = emptyList(),
                )
            }

            assertEquals(3, lastDone)
            val exported = outBytes.toByteArray()
            assertTrue("Exported PDF must be compact (< 25 KB), got ${exported.size}", exported.size < 25 * 1024)

            // 3. Reload exported PDF and verify preserved vector Form XObjects + vector strokes + grid page!
            PDDocument.load(exported).use { outDoc ->
                assertEquals(3, outDoc.numberOfPages)

                // Page 0: Letter PDF preserved as /BgPdf Form XObject + overlay strokes
                val outP0 = outDoc.getPage(0)
                val bg0 = outP0.resources.getXObject(COSName.getPDFName("BgPdf"))
                assertNotNull("Page 0 must preserve source PDF as /BgPdf vector Form XObject", bg0)
                assertEquals(COSName.FORM, bg0.cosObject.getCOSName(COSName.SUBTYPE))
                val c0 = outP0.contents.readBytes().toString(StandardCharsets.US_ASCII)
                assertTrue("Page 0 must invoke /BgPdf Do", c0.contains("/BgPdf Do"))
                assertTrue("Page 0 must contain highlighter /GsHlLt gs", c0.contains("/GsHlLt gs"))

                // Page 1: Rotated source page preserved as /BgPdf Form XObject
                val outP1 = outDoc.getPage(1)
                val bg1 = outP1.resources.getXObject(COSName.getPDFName("BgPdf"))
                assertNotNull("Page 1 must preserve rotated source PDF as /BgPdf Form XObject", bg1)

                // Page 2: Inserted Medium Grid page (pure vector, no /BgPdf)
                val outP2 = outDoc.getPage(2)
                assertTrue("Page 2 must not reference /BgPdf", outP2.resources.xObjectNames.none { it.name == "BgPdf" })
                val c2 = outP2.contents.readBytes().toString(StandardCharsets.US_ASCII)
                assertTrue("Page 2 must draw vector grid lines", c2.contains("0.722 0.722 0.722 RG"))
                assertTrue("Page 2 must draw vector stroke", c2.contains(" S\n") || c2.contains("\nS\n"))
            }
        } finally {
            srcFile.delete()
        }
    }
}
