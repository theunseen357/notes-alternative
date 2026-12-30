package com.notesalternative.app

import com.notesalternative.app.data.NotebookArchiveCodec
import com.notesalternative.app.data.PdfBoxVectorExporter
import com.notesalternative.app.data.PdfTextSearchEngine
import com.notesalternative.app.data.StreamingPdfWriter
import com.notesalternative.app.model.PageHeadingRecord
import com.notesalternative.app.model.PageOutlineHelper
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.PdfExportPageSelection
import com.notesalternative.app.net.GoogleDriveApiClient
import com.notesalternative.app.net.GoogleDriveAuthManager
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class V054FeaturesTest {

    // ---- #28: Vector PDF Merge ----

    @Test
    fun mergePdfPagesVector_preservesVectorTextAndRotationWithoutRasterizing() {
        val tempDir = Files.createTempDirectory("v054_vec_merge").toFile()
        try {
            val srcA = File(tempDir, "lecture_a.pdf")
            val srcB = File(tempDir, "lecture_b.pdf")
            val dest = File(tempDir, "merged.pdf")

            createTextPdf(srcA, listOf("Alpha OpAmp Lab Page 1", "Alpha Bode Plot Page 2"), rotateSecond90 = true)
            createTextPdf(srcB, listOf("Beta Signals Fourier Page 1"), rotateSecond90 = false)

            val ok = PdfBoxVectorExporter.mergePdfPagesVector(
                sourcePages = listOf(
                    srcA.absolutePath to 0,
                    srcB.absolutePath to 0,
                    srcA.absolutePath to 1,
                ),
                destFile = dest,
            )
            assertTrue("Vector merge should succeed", ok)
            assertTrue("Merged PDF should exist and be non-empty", dest.exists() && dest.length() > 500)

            // Raw PDF bytes must NOT contain /DCTDecode (no JPEG rasterization!)
            val rawAscii = String(dest.readBytes(), StandardCharsets.ISO_8859_1)
            assertFalse("Vector merge must not rasterize pages to JPEG", rawAscii.contains("/DCTDecode"))
            assertTrue("Vector merge should embed pages as /Form XObjects", rawAscii.contains("/Subtype /Form"))

            PDDocument.load(dest).use { mergedDoc ->
                assertEquals(3, mergedDoc.numberOfPages)

                // Page 3 came from srcA page 2 which had 90-degree rotation -> landscape mediaBox
                val p3Box = mergedDoc.getPage(2).mediaBox
                assertTrue("Rotated page should swap width > height", p3Box.width > p3Box.height)

                // Verify each merged page preserves the original vector text content stream & font inside /BgPdf Form XObject
                val expectedSnippets = listOf(
                    "Alpha OpAmp Lab Page 1",
                    "Beta Signals Fourier Page 1",
                    "Alpha Bode Plot Page 2",
                )
                expectedSnippets.forEachIndexed { idx, expected ->
                    val form = mergedDoc.getPage(idx).resources.getXObject(COSName.getPDFName("BgPdf")) as? PDFormXObject
                    assertNotNull("Merged page $idx must contain /BgPdf vector Form XObject", form)
                    val streamText = form!!.contents.use { String(it.readBytes(), StandardCharsets.ISO_8859_1) }
                    assertTrue(
                        "Merged page $idx vector stream should preserve '$expected'",
                        streamText.contains(expected),
                    )
                    val fontsDict = form.resources?.cosObject?.getCOSDictionary(COSName.FONT)
                    assertNotNull(
                        "Merged page $idx Form resources must preserve cloned /F1 font dictionary",
                        fontsDict?.getDictionaryObject(COSName.getPDFName("F1")),
                    )
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ---- #21: Real PDF Text Search (English + Hebrew Logical & Visual-Reversed) ----

    @Test
    fun pdfTextSearch_matchesEnglishAndHebrewLogicalVisualAndNiqqud() {
        // English case-insensitive + multi-hit
        val enHit = PdfTextSearchEngine.matchText(
            rawText = "Inverting Amplifier gain equals -Rf/Rin. Another amplifier stage follows.",
            rawQuery = "AMPLIFIER",
        )
        assertNotNull(enHit)
        assertEquals(2, enHit!!.count)
        assertTrue(enHit.snippet.contains("amplifier"))

        // Hebrew logical order: "magber sharet" (\u05DE\u05D2\u05D1\u05E8 \u05E9\u05E8\u05EA)
        val hebrewLogicalQuery = "\u05DE\u05D2\u05D1\u05E8 \u05E9\u05E8\u05EA"
        val logicalText = "Lab 1: \u200F\u05DE\u05B7\u05D2\u05B0\u05D1\u05B5\u05E8 \u05E9\u05B8\u05E8\u05B5\u05EA with feedback"
        val logicalHit = PdfTextSearchEngine.matchText(logicalText, hebrewLogicalQuery)
        assertNotNull("Should match Hebrew with niqqud & RLM stripped", logicalHit)
        assertEquals(1, logicalHit!!.count)

        // Hebrew visual-reversed PDF extraction order: reversed string
        val visualReversedText = "101 ${hebrewLogicalQuery.reversed()} 202"
        val visualHit = PdfTextSearchEngine.matchText(visualReversedText, hebrewLogicalQuery)
        assertNotNull("Should match visual-reversed Hebrew from Moodle/LaTeX PDFs", visualHit)
        assertEquals(1, visualHit!!.count)
        assertTrue(
            "Snippet for visual-reversed hit should be restored to readable logical order",
            visualHit.snippet.contains(hebrewLogicalQuery),
        )
    }

    @Test
    fun pdfTextSearch_unifiesPdfBodyTitlesAndLassoHeadings() {
        val pages = listOf(
            PageRecord(
                id = "p1",
                notebookId = "nb1",
                pageIndex = 0,
                template = PageTemplate.BLANK,
                widthPx = 1754,
                heightPx = 2480,
                updatedAt = 100L,
                pdfPageIndex = 0,
                title = "Theorem Summary",
            ),
            PageRecord(
                id = "p2",
                notebookId = "nb1",
                pageIndex = 1,
                template = PageTemplate.BLANK,
                widthPx = 1754,
                heightPx = 2480,
                updatedAt = 100L,
                pdfPageIndex = 1,
                title = "",
            ),
        )
        val headings = listOf(
            PageHeadingRecord(
                id = "h1",
                notebookId = "nb1",
                pageId = "p2",
                title = "Theorem Proof Step",
                anchorY = 420f,
                previewPath = null,
                createdAt = 100L,
            ),
        )
        val extractedPdfTexts = listOf(
            "Kirchhoff Current Law",
            "Thevenin Equivalent Theorem",
        )

        val hits = PdfTextSearchEngine.searchNotebookPages(pages, headings, extractedPdfTexts, "theorem")
        assertEquals(3, hits.size)
        assertEquals(PdfTextSearchEngine.MatchSource.PAGE_TITLE, hits[0].source)
        assertEquals(0, hits[0].pageIndex)
        assertEquals(1, hits[0].matchBoxes.size)
        assertEquals("Top", PdfTextSearchEngine.describeVerticalPosition(hits[0].matchBoxes))
        assertEquals(PdfTextSearchEngine.MatchSource.HEADING, hits[1].source)
        assertEquals(1, hits[1].pageIndex)
        assertEquals(420f, hits[1].anchorY, 0.01f)
        assertEquals(1, hits[1].matchBoxes.size)
        assertEquals(PdfTextSearchEngine.MatchSource.PDF_TEXT, hits[2].source)
        assertEquals(1, hits[2].pageIndex)
    }

    // ---- v0.57: Visual Match Location Highlight Boxes & Aspect Projection ----

    @Test
    fun pdfTextSearch_computesPerLineMatchBoxesForEnglishAndHebrewGlyphs() {
        fun makeWordGlyphs(word: String, startX: Float, yTop: Float, stepX: Float = 0.03f): List<PdfTextSearchEngine.GlyphBox> =
            word.mapIndexed { i, ch ->
                val l = startX + i * stepX
                PdfTextSearchEngine.GlyphBox(ch.toString(), l, yTop, l + stepX * 0.9f, yTop + 0.025f)
            }

        val a4Aspect = 595f / 842f
        val glyphs = ArrayList<PdfTextSearchEngine.GlyphBox>()
        // Line 1 (Top): "gain stage"
        glyphs += makeWordGlyphs("Gain", 0.10f, 0.12f)
        glyphs += PdfTextSearchEngine.GlyphBox(" ", -1f, -1f, -1f, -1f)
        glyphs += makeWordGlyphs("stage", 0.25f, 0.12f)
        glyphs += PdfTextSearchEngine.GlyphBox(" ", -1f, -1f, -1f, -1f)
        // Line 2 (Bottom): "max gain"
        glyphs += makeWordGlyphs("max", 0.10f, 0.80f)
        glyphs += PdfTextSearchEngine.GlyphBox(" ", -1f, -1f, -1f, -1f)
        glyphs += makeWordGlyphs("gain", 0.55f, 0.80f)

        val enBoxes = PdfTextSearchEngine.computeMatchBoxesFromGlyphs(glyphs, a4Aspect, "GAIN")
        assertEquals("Should produce two separate line boxes for two occurrences", 2, enBoxes.size)
        assertEquals(0.10f, enBoxes[0].left, 0.005f)
        assertEquals(0.12f, enBoxes[0].top, 0.005f)
        assertEquals(0.55f, enBoxes[1].left, 0.005f)
        assertEquals(0.80f, enBoxes[1].top, 0.005f)
        assertEquals("Top", PdfTextSearchEngine.describeVerticalPosition(enBoxes))

        // Visual-reversed Hebrew glyphs on Middle of page (\u05DE\u05D2\u05D1\u05E8 = "magber")
        val hebrewWord = "\u05DE\u05D2\u05D1\u05E8"
        val visualGlyphs = makeWordGlyphs(hebrewWord.reversed(), 0.62f, 0.48f)
        val heBoxes = PdfTextSearchEngine.computeMatchBoxesFromGlyphs(visualGlyphs, a4Aspect, hebrewWord)
        assertEquals("Should highlight visual-reversed Hebrew PDF glyphs", 1, heBoxes.size)
        assertEquals(0.62f, heBoxes[0].left, 0.005f)
        assertEquals("Middle", PdfTextSearchEngine.describeVerticalPosition(heBoxes))
    }

    @Test
    fun pdfTextSearch_projectsMatchBoxesAcrossPortraitAndLandscapeAspects() {
        // 16:9 slide rendered aspect-fitted inside A4 portrait thumbnail (100 x 141.4)
        val slideBox = PdfTextSearchEngine.MatchBox(
            left = 0.0f,
            top = 0.0f,
            right = 1.0f,
            bottom = 1.0f,
            pageAspect = 16f / 9f,
        )
        val projected = PdfTextSearchEngine.projectBoxToCanvas(slideBox, 160f, 226f)
        // Full width 160px, height = 160 / (16/9) = 90px, vertically centered at (226 - 90) / 2 = 68px
        assertEquals(0f, projected[0], 0.5f)
        assertEquals(68f, projected[1], 0.5f)
        assertEquals(160f, projected[2], 0.5f)
        assertEquals(158f, projected[3], 0.5f)

        // Direct canvas coordinates (pageAspect = 0f)
        val directBox = PdfTextSearchEngine.MatchBox(0.1f, 0.8f, 0.9f, 0.9f, pageAspect = 0f)
        val directProj = PdfTextSearchEngine.projectBoxToCanvas(directBox, 100f, 200f)
        assertEquals(10f, directProj[0], 0.01f)
        assertEquals(160f, directProj[1], 0.01f)
        assertEquals(90f, directProj[2], 0.01f)
        assertEquals(180f, directProj[3], 0.01f)
        assertEquals("Bottom", PdfTextSearchEngine.describeVerticalPosition(listOf(directBox)))
        assertNull(PdfTextSearchEngine.describeVerticalPosition(emptyList()))
    }

    // ---- v0.58: Merged Page Search Cards & Tilted-Stylus Back Button Guard ----

    @Test
    fun pdfTextSearch_mergesMultipleHitsOnSamePageForCleanPreviewGrid() {
        val b1 = PdfTextSearchEngine.MatchBox(0.1f, 0.05f, 0.5f, 0.09f)
        val b2 = PdfTextSearchEngine.MatchBox(0.2f, 0.55f, 0.6f, 0.59f)
        val b3 = PdfTextSearchEngine.MatchBox(0.3f, 0.72f, 0.7f, 0.76f)
        val hits = listOf(
            PdfTextSearchEngine.SearchHit(
                pageIndex = 4,
                pageId = "p5",
                matchCount = 1,
                snippet = "Header",
                source = PdfTextSearchEngine.MatchSource.PAGE_TITLE,
                anchorY = -1f,
                matchBoxes = listOf(b1),
            ),
            PdfTextSearchEngine.SearchHit(
                pageIndex = 4,
                pageId = "p5",
                matchCount = 2,
                snippet = "Body match",
                source = PdfTextSearchEngine.MatchSource.PDF_TEXT,
                anchorY = 1364f,
                matchBoxes = listOf(b2, b3),
            ),
            PdfTextSearchEngine.SearchHit(
                pageIndex = 1,
                pageId = "p2",
                matchCount = 1,
                snippet = "Earlier page",
                source = PdfTextSearchEngine.MatchSource.PDF_TEXT,
                anchorY = 400f,
                matchBoxes = listOf(b2),
            ),
        )
        val merged = PdfTextSearchEngine.mergeHitsByPage(hits)
        assertEquals(2, merged.size)
        assertEquals(1, merged[0].pageIndex)
        assertEquals(4, merged[1].pageIndex)
        assertEquals(3, merged[1].matchCount)
        assertEquals(3, merged[1].matchBoxes.size)
        assertEquals(1364f, merged[1].anchorY, 0.01f)
    }

    @Test
    fun tiltedStylusTapGuard_acceptsTiltedLiftOffDriftAndRejectsDeliberateDrags() {
        val guard = com.notesalternative.app.ui.TiltedStylusTapGuard(
            stylusOutsetPx = 68f,
            stylusMaxTravelPx = 96f,
            fingerOutsetPx = 36f,
            fingerMaxTravelPx = 56f,
        )
        // Tilted EMR stylus taps near top-left edge (0..106, 0..88) and drifts 24px past edge on lift-off
        guard.onDown(rawX = 30f, rawY = 25f, timeMs = 1000L, stylus = true, targetLeft = 0f, targetTop = 0f, targetRight = 106f, targetBottom = 88f)
        assertTrue(guard.onMove(rawX = 8f, rawY = 4f))
        assertTrue("Tilted stylus lift-off slightly past top-left button edge should still trigger Back", guard.onUp(rawX = -10f, rawY = -8f, timeMs = 1140L))

        // Deliberate downward drag toward another side-rail button must NOT trigger Back
        guard.onDown(rawX = 50f, rawY = 40f, timeMs = 2000L, stylus = true, targetLeft = 0f, targetTop = 0f, targetRight = 106f, targetBottom = 88f)
        assertFalse(guard.onMove(rawX = 50f, rawY = 190f))
        assertFalse(guard.onUp(rawX = 50f, rawY = 190f, timeMs = 2120L))

        // System gesture cancel must disarm without firing
        guard.onDown(rawX = 40f, rawY = 20f, timeMs = 3000L, stylus = true, targetLeft = 0f, targetTop = 0f, targetRight = 106f, targetBottom = 88f)
        guard.onCancel()
        assertFalse(guard.isArmed)
        assertFalse(guard.onUp(rawX = 40f, rawY = 20f, timeMs = 3080L))
    }

    // ---- v0.60: Offline Handwriting OCR Segmentation, Fuzzy Search & Serialization ----

    @Test
    fun handwritingOcr_segmentsLinesIgnoresMarkersAndSplitsColumns() {
        fun stroke(
            x0: Float,
            y0: Float,
            x1: Float,
            y1: Float,
            t: Long,
            shapeType: Int = com.notesalternative.app.pen.data.ShapeFactory.SHAPE_BRUSH_SCRIBBLE,
        ): com.notesalternative.app.data.HandwritingOcrEngine.RawInkStroke {
            val pts = listOf(
                com.notesalternative.app.data.HandwritingOcrEngine.RawInkPoint(x0, y0, t),
                com.notesalternative.app.data.HandwritingOcrEngine.RawInkPoint(x1, y1, t + 20L),
            )
            return com.notesalternative.app.data.HandwritingOcrEngine.RawInkStroke(
                points = pts,
                shapeType = shapeType,
                left = minOf(x0, x1),
                top = minOf(y0, y1),
                right = maxOf(x0, x1),
                bottom = maxOf(y0, y1),
                startTimeMs = t,
            )
        }

        val pageW = 1000f
        val pageH = 1400f
        val strokes = listOf(
            // Line 1 left column (2 strokes, reversed write time order to verify timestamp sorting)
            stroke(120f, 150f, 170f, 195f, 200L),
            stroke(80f, 152f, 115f, 196f, 100L),
            // Highlighter over Line 1 -> MUST be ignored!
            stroke(70f, 155f, 240f, 190f, 250L, com.notesalternative.app.pen.data.ShapeFactory.SHAPE_MARKER_SCRIBBLE),
            // Line 1 right column (gap > 400px -> separate chunk!)
            stroke(680f, 148f, 760f, 194f, 300L),
            // Wide horizontal divider rule -> MUST be ignored!
            stroke(50f, 300f, 950f, 306f, 350L),
            // Line 2
            stroke(100f, 520f, 190f, 565f, 400L),
        )

        val chunks = com.notesalternative.app.data.HandwritingOcrEngine.groupStrokesIntoLineChunks(strokes, pageW, pageH)
        assertEquals("Should produce 3 text chunks (2 columns on line 1 + 1 on line 2)", 3, chunks.size)
        assertEquals("Line 1 left column should contain 2 strokes sorted by timestamp", 2, chunks[0].strokes.size)
        assertEquals(100L, chunks[0].strokes[0].startTimeMs)
        assertEquals(200L, chunks[0].strokes[1].startTimeMs)
        assertTrue("Right column chunk should sit right of left column", chunks[1].normLeft > 0.60f)
        assertTrue("Line 2 chunk should sit lower on page", chunks[2].normTop > 0.35f)
    }

    @Test
    fun handwritingOcr_matchesHebrewEnglishCandidatesFuzzyAndRoundTripsCache() {
        val engine = com.notesalternative.app.data.HandwritingOcrEngine
        // Hebrew word "laplace" (\u05DC\u05E4\u05DC\u05E1) and fuzzy 1-typo variant (\u05DC\u05E4\u05DC\u05E7)
        val heWord = "\u05DC\u05E4\u05DC\u05E1"
        val heTypo = "\u05DC\u05E4\u05DC\u05E7"
        val hePrefix = "\u05D4\u05EA\u05DE\u05E8\u05EA" // "hatmarat"

        val lines = listOf(
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(
                left = 0.20f,
                top = 0.15f,
                right = 0.85f,
                bottom = 0.20f,
                candidates = listOf("$hePrefix $heTypo", "$hePrefix $heWord"),
            ),
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(
                left = 0.10f,
                top = 0.60f,
                right = 0.80f,
                bottom = 0.65f,
                candidates = listOf("Inverting Amplifler Gain"), // 1-char typo: Amplifler vs Amplifier
            ),
        )

        // Lossless cache round-trip
        val encoded = engine.serializeLinesJson(lines)
        val decoded = engine.parseLinesJson(encoded)
        assertEquals(2, decoded.size)
        assertEquals(lines[0].candidates, decoded[0].candidates)
        assertEquals(lines[1].left, decoded[1].left, 0.001f)

        // Hebrew exact candidate #2 match with RTL right-to-left sub-box projection
        val heHit = engine.matchIndexedLines(decoded, heWord)
        assertNotNull("Should match Hebrew word across Top-K candidates", heHit)
        assertEquals(1, heHit!!.matchBoxes.size)
        assertTrue("Second Hebrew word in RTL line should project left of right edge", heHit.matchBoxes[0].right < 0.72f)

        // Fuzzy 1-character typo match on English handwriting ("Amplifler" matches "amplifier")
        val enHit = engine.matchIndexedLines(decoded, "amplifier")
        assertNotNull("Should fuzzy-match 1-char OCR typo on handwriting", enHit)
        assertEquals(1, enHit!!.matchBoxes.size)
        assertTrue("Middle word in LTR line should project within line bounds", enHit.matchBoxes[0].left > 0.20f && enHit.matchBoxes[0].right < 0.75f)

        // Language router optimization
        val both = listOf(engine.LANG_HE, engine.LANG_EN)
        assertEquals(listOf(engine.LANG_HE), engine.chooseLanguagesForQuery(heWord, both))
        assertEquals(listOf(engine.LANG_EN, engine.LANG_HE), engine.chooseLanguagesForQuery("Laplace", both))
    }

    // ---- v0.61: Push Space Cut-Line Math & Millimeter Formatter ----

    @Test
    fun lassoTransformMath_pushSpaceCutLineAndMillimeterLabel() {
        // Stroke clearly below cutY=500 -> included
        assertTrue(com.notesalternative.app.model.LassoTransformMath.isBelowPushSpaceCutLine(520f, 560f, 500f))
        // Stroke straddling cutY with majority below (mid=510 >= 500) -> included
        assertTrue(com.notesalternative.app.model.LassoTransformMath.isBelowPushSpaceCutLine(490f, 530f, 500f))
        // Stroke right above cutY (mid=460 < 500) -> excluded
        assertFalse(com.notesalternative.app.model.LassoTransformMath.isBelowPushSpaceCutLine(430f, 490f, 500f))
        // ISO A4 height 2480px == 297mm -> 248px ~= 30mm
        assertEquals("+30 mm", com.notesalternative.app.model.LassoTransformMath.formatPushSpaceDeltaLabel(248f, 2480f))
        assertEquals("-15 mm", com.notesalternative.app.model.LassoTransformMath.formatPushSpaceDeltaLabel(-124f, 2480f))
        assertEquals("0 mm", com.notesalternative.app.model.LassoTransformMath.formatPushSpaceDeltaLabel(0f, 2480f))
    }

    // ---- v0.62: Regression Test for ML Kit 19.0.0 RecognitionContext.preContext Requirement ----

    @Test
    fun handwritingOcr_buildsValidMlKitRecognitionContextWithoutThrowing() {
        val ctx = com.notesalternative.app.data.HandwritingOcrEngine.buildRecognitionContext(420f, 88f)
        assertEquals("", ctx.preContext)
        assertNotNull(ctx.writingArea)
        assertEquals(420f, ctx.writingArea!!.width, 0.01f)
        assertEquals(88f, ctx.writingArea!!.height, 0.01f)

        // Handles degenerate / NaN bounds safely
        val safeCtx = com.notesalternative.app.data.HandwritingOcrEngine.buildRecognitionContext(Float.NaN, 0f)
        assertEquals("", safeCtx.preContext)
        assertTrue(safeCtx.writingArea!!.width >= 16f)
        assertTrue(safeCtx.writingArea!!.height >= 16f)
    }

    // ---- v0.63: Large-Word Chunking, Normalized Relative Timestamps, RTL Ordering & Hebrew Finals ----

    @Test
    fun handwritingOcr_keepsLargeHandwrittenWordsUnifiedAndNormalizesTimestampsAndFinals() {
        val engine = com.notesalternative.app.data.HandwritingOcrEngine
        val pageW = 1754f
        val pageH = 2480f

        fun rawStroke(l: Float, t: Float, r: Float, b: Float, t0: Long, t1: Long) =
            com.notesalternative.app.data.HandwritingOcrEngine.RawInkStroke(
                points = listOf(
                    com.notesalternative.app.data.HandwritingOcrEngine.RawInkPoint(l, t, t0),
                    com.notesalternative.app.data.HandwritingOcrEngine.RawInkPoint(r, b, t1),
                ),
                shapeType = com.notesalternative.app.pen.data.ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
                left = l,
                top = t,
                right = r,
                bottom = b,
                startTimeMs = t0,
            )

        // Large test word "test" (~14.5% of page height = 360px tall, matching real Boox test note)
        // plus a 5-minute pause and mixed epoch/zero timestamps to verify timestamp sanitization!
        val epochBase = 1_798_300_000_000L
        val bigWordStrokes = listOf(
            rawStroke(520f, 340f, 610f, 700f, 0L, 0L),                         // tall 't' stem (missing ts)
            rawStroke(480f, 520f, 640f, 540f, epochBase, epochBase + 15L),     // 't' crossbar (epoch ts)
            rawStroke(660f, 510f, 760f, 670f, epochBase + 300_000L, epochBase + 300_020L), // 'e' after 5-min pause
            rawStroke(790f, 505f, 890f, 675f, epochBase + 300_200L, epochBase + 300_218L), // 's'
            rawStroke(920f, 350f, 1020f, 695f, epochBase + 300_400L, epochBase + 300_416L), // tall 't'
        )
        val chunks = engine.groupStrokesIntoLineChunks(bigWordStrokes, pageW, pageH)
        assertEquals("Large 14.5%-tall handwritten word must stay unified in 1 chunk", 1, chunks.size)
        assertEquals(5, chunks[0].strokes.size)

        // Normalized timestamps must start at 0ms, be strictly increasing, and never spike to epoch or 5-min gaps
        val normPts = engine.normalizeChunkStrokePoints(chunks[0], isRtlLanguage = false)
        assertEquals(5, normPts.size)
        assertEquals(0L, normPts[0][0].t)
        var prevT = -1L
        for (st in normPts) {
            for (pt in st) {
                assertTrue("Timestamps must be strictly increasing (prev=$prevT, cur=${pt.t})", pt.t > prevT)
                assertTrue("Normalized timestamps must stay compact (< 5000ms), got ${pt.t}", pt.t < 5_000L)
                prevT = pt.t
            }
        }

        // Missing timestamps: Hebrew (RTL) orders strokes right-to-left, English (LTR) left-to-right
        val untimedChunk = com.notesalternative.app.data.HandwritingOcrEngine.StrokeLineChunk(
            strokes = listOf(
                rawStroke(100f, 200f, 160f, 280f, 0L, 0L),
                rawStroke(300f, 200f, 360f, 280f, 0L, 0L),
            ),
            normLeft = 0.05f, normTop = 0.08f, normRight = 0.21f, normBottom = 0.11f,
            rawLeft = 100f, rawTop = 200f, rawRight = 360f, rawBottom = 280f,
        )
        val rtlOrdered = engine.normalizeChunkStrokePoints(untimedChunk, isRtlLanguage = true)
        val ltrOrdered = engine.normalizeChunkStrokePoints(untimedChunk, isRtlLanguage = false)
        assertTrue("RTL fallback must feed rightmost stroke first", rtlOrdered[0][0].x > rtlOrdered[1][0].x)
        assertTrue("LTR fallback must feed leftmost stroke first", ltrOrdered[0][0].x < ltrOrdered[1][0].x)

        // Hebrew final-letter folding (\u05E9\u05DC\u05D5\u05DE vs \u05E9\u05DC\u05D5\u05DD) + space-collapsed matching
        val heFinalQuery = "\u05E9\u05DC\u05D5\u05DD" // shalom with final mem
        val heNonFinalOcr = "\u05E9\u05DC\u05D5\u05DE" // OCR emitted regular mem
        val heSplitOcr = "\u05E9 \u05DC\u05D5\u05DD"   // OCR inserted a space inside the word
        assertNotNull(
            "Should match Hebrew final vs non-final letter confusion",
            engine.matchIndexedLines(
                listOf(com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.2f, 0.2f, 0.6f, 0.25f, listOf(heNonFinalOcr))),
                heFinalQuery,
            ),
        )
        assertNotNull(
            "Should match Hebrew word split by accidental OCR space",
            engine.matchIndexedLines(
                listOf(com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.2f, 0.3f, 0.6f, 0.35f, listOf(heSplitOcr))),
                heFinalQuery,
            ),
        )
        assertNotNull(
            "Should match English word split by accidental OCR space",
            engine.matchIndexedLines(
                listOf(com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.2f, 0.4f, 0.6f, 0.45f, listOf("te st"))),
                "test",
            ),
        )

        // Versioned cache keys cleanly bypass stale rows across OCR engine upgrades
        assertEquals("he:v4", engine.cacheKeyForLanguage(engine.LANG_HE))
        assertEquals("en-US:v4", engine.cacheKeyForLanguage(engine.LANG_EN))
    }

    // ---- v0.64: Side-by-Side Mixed-Language Word Splitting, Strict Line Separation & Cross-Chunk Multi-Word Search ----

    @Test
    fun handwritingOcr_splitsSideBySideWordsKeepsStackedLinesSeparateAndMatchesCrossLanguageMultiWord() {
        val engine = com.notesalternative.app.data.HandwritingOcrEngine
        val pageW = 1754f
        val pageH = 2480f

        fun rawStroke(l: Float, t: Float, r: Float, b: Float, t0: Long) =
            com.notesalternative.app.data.HandwritingOcrEngine.RawInkStroke(
                points = listOf(
                    com.notesalternative.app.data.HandwritingOcrEngine.RawInkPoint(l, t, t0),
                    com.notesalternative.app.data.HandwritingOcrEngine.RawInkPoint(r, b, t0 + 25L),
                ),
                shapeType = com.notesalternative.app.pen.data.ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
                left = l,
                top = t,
                right = r,
                bottom = b,
                startTimeMs = t0,
            )

        // Line 1: two side-by-side words ("hebrewWord" on left + "test" on right, 90px apart)
        // Line 2: directly underneath with 28px whitespace gap -> MUST NOT merge into Line 1!
        val strokes = listOf(
            // Word 1 on Line 1 (x=300..470, y=400..470, letter gaps ~12px)
            rawStroke(300f, 400f, 345f, 470f, 100L),
            rawStroke(358f, 402f, 405f, 468f, 200L),
            rawStroke(418f, 400f, 470f, 470f, 300L),
            // Word 2 on Line 1 (x=560..710, y=402..472 -> 90px word gap > wordGapPx)
            rawStroke(560f, 402f, 600f, 472f, 600L),
            rawStroke(612f, 412f, 652f, 470f, 700L),
            rawStroke(665f, 400f, 710f, 472f, 800L),
            // Line 2 directly underneath (y=500..570 -> 28px vertical gap, ZERO overlap with Line 1!)
            rawStroke(310f, 500f, 360f, 570f, 1200L),
            rawStroke(374f, 502f, 424f, 568f, 1300L),
        )

        val chunks = engine.groupStrokesIntoLineChunks(strokes, pageW, pageH)
        val wordChunks = chunks.filter { !it.isPhraseBackup }
        val phraseChunks = chunks.filter { it.isPhraseBackup }

        assertEquals("Should split Line 1 into 2 words + Line 2 into 1 word = 3 word chunks", 3, wordChunks.size)
        assertEquals("Line 1's 2-word segment should also emit 1 phrase backup chunk", 1, phraseChunks.size)
        assertEquals(3, wordChunks[0].strokes.size)
        assertEquals(3, wordChunks[1].strokes.size)
        assertEquals(2, wordChunks[2].strokes.size)
        assertTrue("Line 2 must stay vertically separated from Line 1", wordChunks[2].normTop > wordChunks[0].normBottom)

        // Serialization round-trip preserves isPhraseBackup flag
        val heWord = "\u05D1\u05D3\u05D9\u05E7\u05D4" // "bdika"
        val indexed = listOf(
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.17f, 0.16f, 0.27f, 0.19f, listOf(heWord), isPhraseBackup = false),
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.32f, 0.16f, 0.41f, 0.19f, listOf("test"), isPhraseBackup = false),
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.17f, 0.16f, 0.41f, 0.19f, listOf("$heWord test"), isPhraseBackup = true),
        )
        val roundTripped = engine.parseLinesJson(engine.serializeLinesJson(indexed))
        assertEquals(3, roundTripped.size)
        assertFalse(roundTripped[0].isPhraseBackup)
        assertTrue(roundTripped[2].isPhraseBackup)

        // Searching "test" must match the TIGHT word box (0.32..0.41), NOT duplicate with the wider phrase box
        val singleHit = engine.matchIndexedLines(roundTripped, "test")
        assertNotNull(singleHit)
        assertEquals(1, singleHit!!.matchBoxes.size)
        assertTrue("Highlight box must tightly wrap 'test'", singleHit.matchBoxes[0].left >= 0.30f && singleHit.matchBoxes[0].right <= 0.43f)

        // Cross-language multi-word query ("hebrewWord test") when each language recognized ONLY its own word
        val separateLangLines = listOf(
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.17f, 0.16f, 0.27f, 0.19f, listOf(heWord)),
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.32f, 0.16f, 0.41f, 0.19f, listOf("test")),
        )
        val multiHit = engine.matchIndexedLines(separateLangLines, "$heWord test")
        assertNotNull("Cross-language multi-word query must match across separate word chunks", multiHit)
        assertEquals("Should highlight both matched words", 2, multiHit!!.matchBoxes.size)

        // Script-boundary tokenization splits glued Hebrew+English with 1-char typo + 2-edit long-word fuzzy match
        val heGluedTypo = "\u05D1\u05D3\u05D9\u05E7\u05EAtest" // 1-char typo in Hebrew glued to "test"
        val gluedLines = listOf(
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.15f, 0.30f, 0.50f, 0.34f, listOf(heGluedTypo)),
            com.notesalternative.app.data.HandwritingOcrEngine.IndexedOcrLine(0.15f, 0.40f, 0.55f, 0.44f, listOf("diferentlal")), // 2 edits from "differential"
        )
        assertNotNull("Script-aware tokenizer must fuzzy-match Hebrew word glued to English", engine.matchIndexedLines(gluedLines, heWord))
        assertNotNull("7+ char technical word must tolerate up to 2 OCR character confusions", engine.matchIndexedLines(gluedLines, "differential"))
    }

    // ---- v0.65: Crisp Search Preview Stroke Weights, Exact OCR Highlight Alignment & 5-Layer Palm Rejection ----

    @Test
    fun searchPreviewAndOcrAlignment_usesNaturalStrokeWeightAndSharedPageGeometry() {
        val sxSearch = com.notesalternative.app.model.PagePreviewGeometry.SEARCH_PREVIEW_WIDTH_PX.toFloat() / 1754f
        val w035Search = com.notesalternative.app.model.PagePreviewGeometry.computeSearchPreviewStrokeWidthPx(0.35f, sxSearch, isMarker = false)
        val w035OldThumbUpscaled = com.notesalternative.app.model.PagePreviewGeometry.computeThumbnailStrokeWidthPx(0.35f, 540f / 1754f, isMarker = false) * (860f / 540f)
        // True 0.35mm pen at 860px preview width should be ~2.1px (NOT ~3.7px bloated!)
        assertTrue("Search preview 0.35mm stroke should stay sleek (~2.1px), got $w035Search", w035Search in 1.5f..2.5f)
        assertTrue("Search preview stroke should be noticeably sleeker than upscaled 4-col thumbnail", w035Search < w035OldThumbUpscaled * 0.75f)

        val (searchW, searchH) = com.notesalternative.app.model.PagePreviewGeometry.computeThumbnailPixelSize(
            pageWidthPx = 1754,
            pageHeightPx = 2480,
            baseWidthPx = com.notesalternative.app.model.PagePreviewGeometry.SEARCH_PREVIEW_WIDTH_PX,
        )
        assertEquals(860, searchW)
        assertEquals(1216, searchH)

        // v0.68: Exact ISO A4 cover aspect height for Library cards (1754:2480 = 1:1.4139)
        assertEquals(764, com.notesalternative.app.model.PagePreviewGeometry.computeA4HeightPx(540))
        assertEquals(283, com.notesalternative.app.model.PagePreviewGeometry.computeA4HeightPx(200))
        assertEquals(62, com.notesalternative.app.model.PagePreviewGeometry.computeA4HeightPx(44))
        assertEquals(0, com.notesalternative.app.model.PagePreviewGeometry.computeA4HeightPx(0))

        // HandwritingOcrEngine must resolve IDENTICAL page dimensions to PagePreviewGeometry so boxes align 1:1
        val legacyPage = PageRecord("p-legacy", "nb", 0, PageTemplate.GRID, 1860, 2480, 100L, -1)
        val (ocrW, ocrH) = com.notesalternative.app.data.HandwritingOcrEngine.resolveEffectivePageDimensions(
            page = legacyPage,
            editorWidthPx = 1754,
            editorHeightPx = 2480,
        )
        assertEquals(1754f, ocrW, 0.01f)
        assertEquals(2480f, ocrH, 0.01f)
    }

    @Test
    fun palmRejectionGuard_blocksStylusProximityPalmBlobsStaleRestAndAllowsDeliberatePinch() {
        val guard = com.notesalternative.app.model.PalmRejectionGuard

        // Layer 1: Active stylus contact or recent hover blocks capacitive touch (180ms crisp cooldown)
        assertTrue(guard.isBlockedByStylusActivity(nowMs = 10_000L, stylusTouching = true, lastStylusEventMs = 9_000L))
        assertTrue(guard.isBlockedByStylusActivity(nowMs = 10_120L, stylusTouching = false, lastStylusEventMs = 10_000L))
        assertFalse(guard.isBlockedByStylusActivity(nowMs = 10_220L, stylusTouching = false, lastStylusEventMs = 10_000L))

        // Layer 2: Hardware TOOL_TYPE_PALM, FLAG_CANCELED, and oversized palm blobs rejected; normal fingertip passes
        assertTrue(guard.isPalmPointer(toolType = guard.TOOL_TYPE_PALM, eventFlags = 0, touchMajorPx = 60f, normalizedSize = 0.1f))
        assertTrue(guard.isPalmPointer(toolType = 1, eventFlags = guard.MOTION_FLAG_CANCELED, touchMajorPx = 60f, normalizedSize = 0.1f))
        assertTrue(guard.isPalmPointer(toolType = 1, eventFlags = 0, touchMajorPx = 240f, normalizedSize = 0.2f))
        assertTrue(guard.isPalmPointer(toolType = 1, eventFlags = 0, touchMajorPx = 80f, normalizedSize = 0.5f))
        assertFalse(guard.isPalmPointer(toolType = 1, eventFlags = 0, touchMajorPx = 95f, normalizedSize = 0.18f))

        // Layer 3: Strict 2-finger synchronous pinch passes; 3+ palm contacts or stale resting palm heel rejected
        assertTrue(guard.isValidTwoFingerPinchCandidate(pointerCount = 2, firstPointerAgeMs = 120L, initialSpanPx = 320f))
        assertFalse(guard.isValidTwoFingerPinchCandidate(pointerCount = 3, firstPointerAgeMs = 100L, initialSpanPx = 320f))
        assertFalse(guard.isValidTwoFingerPinchCandidate(pointerCount = 2, firstPointerAgeMs = 1200L, initialSpanPx = 320f))
        assertFalse(guard.isValidTwoFingerPinchCandidate(pointerCount = 2, firstPointerAgeMs = 80L, initialSpanPx = 50f))

        // Layer 5: Retroactive abort triggers when stylus enters hover within 500ms of an accidental palm zoom start
        assertTrue(guard.shouldAbortActiveGestureOnStylusArrival(nowMs = 5_300L, gestureStartedAtMs = 5_000L))
        assertFalse(guard.shouldAbortActiveGestureOnStylusArrival(nowMs = 6_000L, gestureStartedAtMs = 5_000L))

        // v0.66/v0.67/v0.94: Calibrated 2/3-finger double-tap validation (responsive with hovering pen, still palm-safe!)
        // Pen hovering (not touching) allows immediate other-hand 2-finger Undo after 110ms touch cooldown
        assertTrue(guard.isTapBlockedByStylusTouch(nowMs = 10_000L, stylusTouching = true, lastStylusTouchMs = 10_000L))
        assertTrue(guard.isTapBlockedByStylusTouch(nowMs = 10_080L, stylusTouching = false, lastStylusTouchMs = 10_000L))
        assertFalse(guard.isTapBlockedByStylusTouch(nowMs = 10_150L, stylusTouching = false, lastStylusTouchMs = 10_000L))

        assertTrue(
            "Natural crisp 2-finger fingertip tap (even with ~55px roll on 300 PPI) should pass",
            guard.isValidMultiFingerTap(
                fingerCount = 2,
                tapDurationMs = 140L,
                firstPointerAgeAtMultiMs = 60L,
                maxMovePx = 55f,
                spanPx = 180f,
                invalidated = false,
                maxSpanDeltaPx = 65f,
            ),
        )
        assertFalse(
            "Moving/sliding palm (>72px) must NEVER qualify as tap Undo",
            guard.isValidMultiFingerTap(2, 110L, 25L, maxMovePx = 110f, spanPx = 180f, invalidated = false),
        )
        assertFalse(
            "Bounced palm (invalidated=true) must NEVER qualify as tap Undo",
            guard.isValidMultiFingerTap(2, 110L, 25L, maxMovePx = 10f, spanPx = 180f, invalidated = true),
        )
        assertFalse(
            "Resting palm heel sitting >180ms before pinky arrives must NOT qualify",
            guard.isValidMultiFingerTap(2, 120L, firstPointerAgeAtMultiMs = 260L, maxMovePx = 8f, spanPx = 180f, invalidated = false),
        )
        assertFalse(
            "Wide palm-to-wrist span (>640px) must NOT qualify as 2-finger tap",
            guard.isValidMultiFingerTap(2, 95L, 20L, maxMovePx = 8f, spanPx = 720f, invalidated = false),
        )
        assertFalse(
            "Slow resting hand (>320ms) must NOT qualify as tap",
            guard.isValidMultiFingerTap(2, tapDurationMs = 380L, 20L, maxMovePx = 8f, spanPx = 180f, invalidated = false),
        )

        // Double-tap pairing allows fast (25ms) to casual (460ms) taps within 260px, rejects <15ms chatter & cross-page drift
        assertTrue(guard.isValidDoubleTapPair(2, 2, gapBetweenTapsMs = 25L, focusDriftPx = 45f))
        assertTrue(guard.isValidDoubleTapPair(2, 2, gapBetweenTapsMs = 460L, focusDriftPx = 180f))
        assertFalse("Sub-15ms capacitive chatter must NOT pair", guard.isValidDoubleTapPair(2, 2, gapBetweenTapsMs = 8L, focusDriftPx = 20f))
        assertFalse("Two hand landings >260px apart across page must NOT pair", guard.isValidDoubleTapPair(2, 2, gapBetweenTapsMs = 180L, focusDriftPx = 340f))

        // v0.78: Dedicated 3-finger Redo tolerances allow natural 3-finger landing skew, wider span & slightly longer contact
        assertTrue(
            "Natural 3-finger tap with slight finger-arrival skew and wider 3-finger span should pass",
            guard.isValidMultiFingerTap(
                fingerCount = 3,
                tapDurationMs = 360L,
                firstPointerAgeAtMultiMs = 210L,
                maxMovePx = 48f,
                spanPx = 700f,
                invalidated = false,
                maxSpanDeltaPx = 50f,
            ),
        )
        assertTrue(
            "3-finger double-tap Redo pair should match",
            guard.isValidDoubleTapPair(3, 3, gapBetweenTapsMs = 160L, focusDriftPx = 90f),
        )
        assertFalse(
            "Mismatched 2-finger then 3-finger taps must NOT pair",
            guard.isValidDoubleTapPair(2, 3, gapBetweenTapsMs = 120L, focusDriftPx = 20f),
        )
        assertFalse(
            "3-finger tap exceeding 380ms duration must be rejected",
            guard.isValidMultiFingerTap(3, tapDurationMs = 420L, firstPointerAgeAtMultiMs = 80L, maxMovePx = 12f, spanPx = 360f, invalidated = false),
        )
        assertFalse(
            "3-finger tap exceeding 760px span (palm-to-wrist) must be rejected",
            guard.isValidMultiFingerTap(3, tapDurationMs = 120L, firstPointerAgeAtMultiMs = 60L, maxMovePx = 12f, spanPx = 820f, invalidated = false),
        )
        assertFalse(
            "3-finger tap with sliding finger drift (>72px) must be rejected",
            guard.isValidMultiFingerTap(3, tapDurationMs = 120L, firstPointerAgeAtMultiMs = 60L, maxMovePx = 95f, spanPx = 360f, invalidated = false),
        )
    }

    // ---- #22: Page Selection Picker Logic & Embedded PDF Bookmarks (/Outlines) ----

    @Test
    fun pageSelection_parsesRangesFormatsSummaryAndRemapsBookmarks() {
        assertEquals(setOf(0, 2, 3, 4, 7), PdfExportPageSelection.parsePageRangeInput("1, 3-5, 8", 10))
        assertEquals(setOf(3, 4, 5), PdfExportPageSelection.parsePageRangeInput("6-4", 10))
        assertEquals(setOf(0, 9), PdfExportPageSelection.parsePageRangeInput("1, 10, 99", 10))
        assertTrue(PdfExportPageSelection.parsePageRangeInput("   ", 10).isEmpty())

        assertEquals("All 12 pages", PdfExportPageSelection.formatSelectionSummary(null, 12))
        assertEquals(
            "4 of 12 pages (p. 2, 4\u20136)",
            PdfExportPageSelection.formatSelectionSummary(setOf(1, 3, 4, 5), 12),
        )

        val allPages = listOf(
            PageRecord("p0", "nb", 0, PageTemplate.GRID, 1754, 2480, 10L, -1, title = "Intro"),
            PageRecord("p1", "nb", 1, PageTemplate.GRID, 1754, 2480, 10L, -1, title = "Chapter 1"),
            PageRecord("p2", "nb", 2, PageTemplate.GRID, 1754, 2480, 10L, -1, isBookmarked = true),
            PageRecord("p3", "nb", 3, PageTemplate.GRID, 1754, 2480, 10L, -1, title = "Appendix"),
        )
        val subset = PdfExportPageSelection.filterSelectedPages(allPages, setOf(1, 2))
        assertEquals(listOf("p1", "p2"), subset.map { it.id })

        val headings = listOf(
            PageHeadingRecord("h1", "nb", "p1", "Key Formula", 300f, null, 10L),
            PageHeadingRecord("h2", "nb", "p3", "Excluded Heading", 300f, null, 10L),
        )
        val bookmarks = PdfExportPageSelection.buildExportBookmarks(subset, emptyList(), headings)
        assertTrue("Should contain Chapter 1 mapped to exported page 0", bookmarks.any { it.title == "Chapter 1" && it.targetPageIndex == 0 })
        assertTrue("Should contain Key Formula mapped to exported page 0", bookmarks.any { it.title == "Key Formula" && it.targetPageIndex == 0 })
        assertTrue("Should include starred page p2 mapped to exported page 1", bookmarks.any { it.targetPageIndex == 1 && it.title.contains("3") })
        assertFalse("Should exclude headings from unselected pages", bookmarks.any { it.title == "Excluded Heading" })
    }

    @Test
    fun streamingPdfWriter_embedsValidUnicodeAndHebrewOutlines() {
        val hebrewTitle = "\u05E4\u05E8\u05E7 1 - \u05DE\u05D1\u05D5\u05D0"
        val baos = ByteArrayOutputStream()
        val writer = StreamingPdfWriter(baos)
        writer.addBlankPage(595, 842)
        writer.addBlankPage(595, 842)
        writer.finish(
            bookmarks = listOf(
                StreamingPdfWriter.BookmarkItem(title = "Cover Page", targetPageIndex = 0),
                StreamingPdfWriter.BookmarkItem(title = hebrewTitle, targetPageIndex = 1),
            ),
        )
        val bytes = baos.toByteArray()
        PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
            assertEquals(2, doc.numberOfPages)
            val outline = doc.documentCatalog.documentOutline
            assertNotNull("PDF must contain /Outlines catalog entry", outline)
            val first = outline!!.firstChild
            assertNotNull(first)
            assertEquals("Cover Page", first!!.title)
            val second = first.nextSibling
            assertNotNull(second)
            assertEquals(hebrewTitle, second!!.title)
        }
    }

    @Test
    fun pdfBoxVectorExporter_embedsHierarchicalOutlines() {
        val tempDir = Files.createTempDirectory("v054_vec_outline").toFile()
        try {
            val src = File(tempDir, "src.pdf")
            createTextPdf(src, listOf("Page One", "Page Two"), rotateSecond90 = false)
            val baos = ByteArrayOutputStream()
            PdfBoxVectorExporter.exportPdfBackedNotebook(
                sourcePdfFile = src,
                totalPages = 2,
                outputStream = baos,
                bookmarks = listOf(
                    PdfBoxVectorExporter.PdfBookmarkItem("Unit 1", targetPageIndex = 0, level = 0),
                    PdfBoxVectorExporter.PdfBookmarkItem("Section 1.1", targetPageIndex = 1, level = 1),
                ),
            ) { idx ->
                PdfBoxVectorExporter.PageExportSpec(
                    pageWidthPx = 1754,
                    pageHeightPx = 2480,
                    pageWidthPt = 595.28f,
                    pageHeightPt = 841.89f,
                    template = null,
                    pdfPageIndex = idx,
                    strokes = emptyList(),
                    images = emptyList(),
                    tapes = emptyList(),
                )
            }
            PDDocument.load(ByteArrayInputStream(baos.toByteArray())).use { doc ->
                assertEquals(2, doc.numberOfPages)
                val outline = doc.documentCatalog.documentOutline
                assertNotNull(outline)
                val unit = outline!!.firstChild
                assertNotNull(unit)
                assertEquals("Unit 1", unit!!.title)
                val child = unit.firstChild
                assertNotNull("Level-1 bookmark should nest under level-0 parent", child)
                assertEquals("Section 1.1", child!!.title)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ---- #23: Lock Image Archive Round-Trip & Legacy Compatibility ----

    @Test
    fun notebookArchiveCodec_roundTripsLockedImagesAndLegacyArchives() {
        val sampleImg = byteArrayOf(1, 2, 3, 4, 5, 6)
        val bundle = NotebookArchiveCodec.NotebookBundle(
            id = "nb-lock-test",
            title = "Circuit Diagrams",
            folderName = "EE/Labs",
            defaultTemplate = PageTemplate.GRID,
            createdAt = 1000L,
            updatedAt = 2000L,
            pages = listOf(
                NotebookArchiveCodec.PageBundle(
                    id = "pg-1",
                    pageIndex = 0,
                    template = PageTemplate.GRID,
                    pdfPageIndex = -1,
                    widthPx = 1754,
                    heightPx = 2480,
                    updatedAt = 2000L,
                    shapesBlob = ByteArray(0),
                ),
            ),
            images = listOf(
                NotebookArchiveCodec.ImageBundle("img-locked", "pg-1", "img1.png", 10f, 20f, 300f, 200f, 0, sampleImg, locked = true),
                NotebookArchiveCodec.ImageBundle("img-free", "pg-1", "img2.png", 40f, 50f, 150f, 100f, 1, sampleImg, locked = false),
            ),
            pdfBytes = null,
        )

        val baos = ByteArrayOutputStream()
        NotebookArchiveCodec.writeArchive(bundle, baos)
        val restored = NotebookArchiveCodec.readArchive(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(restored)
        assertEquals(2, restored!!.images.size)
        val byId = restored.images.associateBy { it.id }
        assertTrue("Locked image flag must round-trip as true", byId["img-locked"]!!.locked)
        assertFalse("Unlocked image flag must round-trip as false", byId["img-free"]!!.locked)
        assertArrayEquals(sampleImg, byId["img-locked"]!!.fileBytes)

        // Legacy archive without 10th `locked` column in images.txt must default to locked = false
        val legacyZip = ByteArrayOutputStream()
        ZipOutputStream(legacyZip).use { zos ->
            zos.putNextEntry(ZipEntry("meta.txt"))
            zos.write("id=nb-legacy\ntitle=Old\ndefaultTemplate=blank\ncreatedAt=1\nupdatedAt=2\n".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("pages.txt"))
            zos.write("page|pg-1|0|blank|-1|1754|2480|2||0\n".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("images.txt"))
            zos.write("img|img-old|pg-1|legacy.png|10.0|20.0|100.0|80.0|0\n".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("media/legacy.png"))
            zos.write(sampleImg)
            zos.closeEntry()
        }
        val legacyRestored = NotebookArchiveCodec.readArchive(ByteArrayInputStream(legacyZip.toByteArray()))
        assertNotNull(legacyRestored)
        assertEquals(1, legacyRestored!!.images.size)
        assertFalse("Legacy image entry without locked column must default to unlocked", legacyRestored.images[0].locked)
    }

    // ---- #17: Google Drive OAuth PKCE & Drive API v3 Helpers ----

    @Test
    fun googleDriveAuth_rfc7636PkceVectorAndAuthUrlAndQueryParser() {
        // Official RFC 7636 Appendix B test vector
        val rfcVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expectedChallenge, GoogleDriveAuthManager.computeCodeChallengeS256(rfcVerifier))

        val url = GoogleDriveAuthManager.buildAuthorizationUrl(
            clientId = "12345.apps.googleusercontent.com",
            redirectUri = GoogleDriveAuthManager.ANDROID_REDIRECT_URI,
            codeChallenge = expectedChallenge,
            state = "st-abc",
        )
        assertTrue(url.startsWith("https://accounts.google.com/o/oauth2/v2/auth?"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("access_type=offline"))
        assertTrue(url.contains("prompt=consent"))
        assertTrue(url.contains("drive.file"))

        val parsedOk = GoogleDriveAuthManager.parseOAuthQueryString("state=st-abc&code=4%2F0AfJohX&scope=drive.file")
        assertEquals("4/0AfJohX", parsedOk.code)
        assertEquals("st-abc", parsedOk.state)
        assertNull(parsedOk.error)

        val parsedErr = GoogleDriveAuthManager.parseOAuthQueryString("error=access_denied&state=st-abc")
        assertEquals("access_denied", parsedErr.error)
        assertNull(parsedErr.code)
    }

    @Test
    fun googleDriveApi_escapesQueriesAndBuildsMultipartRelated() {
        assertEquals("O\\'Reilly\\\\Notes", GoogleDriveApiClient.escapeDriveQueryLiteral("O'Reilly\\Notes"))

        val payload = byteArrayOf(0x25, 0x50, 0x44, 0x46) // "%PDF"
        val body = GoogleDriveApiClient.buildMultipartRelatedBody(
            metadataJson = "{\"name\":\"Calc 2.pdf\"}",
            mimeType = "application/pdf",
            contentBytes = payload,
            boundary = "bnd123",
        )
        val text = String(body, StandardCharsets.UTF_8)
        assertTrue(text.startsWith("--bnd123\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{\"name\":\"Calc 2.pdf\"}\r\n"))
        assertTrue(text.contains("--bnd123\r\nContent-Type: application/pdf\r\n\r\n%PDF\r\n--bnd123--\r\n"))
    }

    // ---- Helper: build real PDFBox vector PDF with searchable text (zero Android AssetManager deps) ----

    private fun createTextPdf(dest: File, pageLines: List<String>, rotateSecond90: Boolean) {
        PDDocument().use { doc ->
            // Build a self-contained Type1 font dict with explicit /Widths + /ToUnicode CMap
            // so pure-JVM PDFTextStripper works without Android AssetManager AFM files.
            val widths = COSArray().apply {
                for (c in 32..126) add(COSInteger.get(550L))
            }
            val cmapText = """
                /CIDInit /ProcSet findresource begin
                12 dict begin
                begincmap
                /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                /CMapName /Adobe-Identity-UCS def
                /CMapType 2 def
                1 begincodespacerange
                <20> <7E>
                endcodespacerange
                1 beginbfrange
                <20> <7E> <0020>
                endbfrange
                endcmap
                CMapName currentdict /CMap defineresource pop
                end
                end
            """.trimIndent()
            val toUnicode = doc.document.createCOSStream().apply {
                createOutputStream().use { os -> os.write(cmapText.toByteArray(StandardCharsets.US_ASCII)) }
            }
            val fontDescriptor = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT_DESC)
                setName(COSName.FONT_NAME, "TestSans")
                setInt(COSName.FLAGS, 32)
                setInt(COSName.ASCENT, 750)
                setInt(COSName.DESCENT, -250)
                setInt(COSName.CAP_HEIGHT, 700)
                setInt(COSName.ITALIC_ANGLE, 0)
                setInt(COSName.STEM_V, 80)
                setItem(
                    COSName.FONT_BBOX,
                    COSArray().apply {
                        add(COSInteger.get(0))
                        add(COSInteger.get(-250))
                        add(COSInteger.get(1000))
                        add(COSInteger.get(750))
                    },
                )
            }
            val fontDict = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT)
                setItem(COSName.SUBTYPE, COSName.TYPE1)
                setName(COSName.BASE_FONT, "TestSans")
                setInt(COSName.FIRST_CHAR, 32)
                setInt(COSName.LAST_CHAR, 126)
                setItem(COSName.WIDTHS, widths)
                setItem(COSName.ENCODING, COSName.WIN_ANSI_ENCODING)
                setItem(COSName.FONT_DESC, fontDescriptor)
                setItem(COSName.TO_UNICODE, toUnicode)
            }

            pageLines.forEachIndexed { idx, line ->
                val page = PDPage(PDRectangle.A4)
                if (rotateSecond90 && idx == 1) {
                    page.rotation = 90
                }
                val resources = COSDictionary().apply {
                    setItem(
                        COSName.FONT,
                        COSDictionary().apply {
                            setItem(COSName.getPDFName("F1"), fontDict)
                        },
                    )
                }
                page.cosObject.setItem(COSName.RESOURCES, resources)
                val escaped = line.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
                val content = "BT /F1 14 Tf 72 700 Td ($escaped) Tj ET\n"
                val contentStream = doc.document.createCOSStream().apply {
                    createOutputStream().use { os -> os.write(content.toByteArray(StandardCharsets.US_ASCII)) }
                }
                page.cosObject.setItem(COSName.CONTENTS, contentStream)
                doc.addPage(page)
            }
            doc.save(dest)
        }
    }
}
