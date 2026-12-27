package com.notesalternative.app

import com.notesalternative.app.data.NotebookArchiveCodec
import com.notesalternative.app.model.PageHeadingRecord
import com.notesalternative.app.model.PageOutlineHelper
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.model.PageTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PageOutlineHelperTest {

    @Test
    fun buildsOutlineAndBookmarksAndMapsPdfIndicesAcrossInsertedBlankPages() {
        val pages = listOf(
            PageRecord("p0", "nb", 0, PageTemplate.BLANK, 1754, 2480, 100L, pdfPageIndex = 0, title = "Cover Notes", isBookmarked = false),
            PageRecord("p1", "nb", 1, PageTemplate.GRID, 1754, 2480, 101L, pdfPageIndex = -1, title = "Extra Scratch Sheet", isBookmarked = true),
            PageRecord("p2", "nb", 2, PageTemplate.BLANK, 1754, 2480, 102L, pdfPageIndex = 1, title = "", isBookmarked = true),
            PageRecord("p3", "nb", 3, PageTemplate.BLANK, 1754, 2480, 103L, pdfPageIndex = 2, title = "", isBookmarked = false),
        )
        val pdfToc = listOf(
            PageOutlineHelper.PdfOutlineRawItem("Chapter 1: Vectors", pdfPageIndex = 0, level = 0),
            PageOutlineHelper.PdfOutlineRawItem("1.1 Curl and Divergence", pdfPageIndex = 1, level = 1),
            PageOutlineHelper.PdfOutlineRawItem("Chapter 2: Stokes Theorem", pdfPageIndex = 2, level = 0),
        )

        val bookmarks = PageOutlineHelper.buildBookmarkedPages(pages)
        assertEquals(listOf("p1", "p2"), bookmarks.map { it.id })

        val outline = PageOutlineHelper.buildOutlineEntries(pages, pdfToc)
        assertEquals(5, outline.size)
        // First 2 are user titles
        assertEquals(PageOutlineHelper.OutlineSource.USER_TITLE, outline[0].source)
        assertEquals("Cover Notes", outline[0].title)
        assertEquals(0, outline[0].pageIndex)
        assertEquals("Extra Scratch Sheet", outline[1].title)
        assertEquals(1, outline[1].pageIndex)
        assertTrue(outline[1].isBookmarked)

        // PDF page 1 should map to actual notebook pageIndex = 2 (skipping inserted scratch page!)
        assertEquals(PageOutlineHelper.OutlineSource.PDF_OUTLINE, outline[3].source)
        assertEquals("1.1 Curl and Divergence", outline[3].title)
        assertEquals(1, outline[3].level)
        assertEquals(2, outline[3].pageIndex)
        assertTrue(outline[3].isBookmarked)
        assertEquals(3, outline[4].pageIndex)
    }

    @Test
    fun parsesNestedPdfOutlinesWithLiteralUtf16AndNamedDestinations() {
        // Minimal valid synthetic PDF with 3 pages, binary stream payload, /Outlines tree (nested),
        // direct /Dest array, /A GoTo named dest via /Names /Dests, and UTF-16BE hex title.
        val utf16HexTitle = "FEFF004300680061007000740065007200200032" // "Chapter 2" in UTF-16BE
        val pdf = """
            %PDF-1.4
            1 0 obj
            << /Type /Catalog /Pages 2 0 R /Outlines 6 0 R /Names 10 0 R >>
            endobj
            2 0 obj
            << /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>
            endobj
            3 0 obj
            << /Type /Page /Parent 2 0 R /Contents 12 0 R >>
            endobj
            4 0 obj
            << /Type /Page /Parent 2 0 R >>
            endobj
            5 0 obj
            << /Type /Page /Parent 2 0 R >>
            endobj
            6 0 obj
            << /Type /Outlines /First 7 0 R /Last 9 0 R /Count 3 >>
            endobj
            7 0 obj
            << /Title (Chapter 1 \(Intro\)) /Parent 6 0 R /Next 9 0 R /First 8 0 R /Dest [3 0 R /Fit] >>
            endobj
            8 0 obj
            << /Title (Section 1.1) /Parent 7 0 R /A << /S /GoTo /D (sec.1.1) >> >>
            endobj
            9 0 obj
            << /Title <$utf16HexTitle> /Parent 6 0 R /Dest [5 0 R /XYZ 0 792 0] >>
            endobj
            10 0 obj
            << /Dests 11 0 R >>
            endobj
            11 0 obj
            << /Names [(sec.1.1) [4 0 R /Fit]] >>
            endobj
            12 0 obj
            << /Length 25 >>
            stream
            BT /F1 12 Tf (Hello) Tj ET
            endstream
            endobj
            trailer
            << /Root 1 0 R >>
            %%EOF
        """.trimIndent()

        val items = PageOutlineHelper.parsePdfOutlineBytes(pdf.toByteArray(Charsets.ISO_8859_1))
        assertEquals(3, items.size)

        assertEquals("Chapter 1 (Intro)", items[0].title)
        assertEquals(0, items[0].pdfPageIndex)
        assertEquals(0, items[0].level)

        assertEquals("Section 1.1", items[1].title)
        assertEquals(1, items[1].pdfPageIndex)
        assertEquals(1, items[1].level)

        assertEquals("Chapter 2", items[2].title)
        assertEquals(2, items[2].pdfPageIndex)
        assertEquals(0, items[2].level)
    }

    @Test
    fun archiveCodecRoundTripsPageTitlesAndBookmarksBackwardsCompatibly() {
        val bundle = NotebookArchiveCodec.NotebookBundle(
            id = "nb-outline-1",
            title = "Signals & Systems",
            folderName = "EE/Year 2",
            defaultTemplate = PageTemplate.MEDIUM_GRID,
            createdAt = 1000L,
            updatedAt = 2000L,
            pages = listOf(
                NotebookArchiveCodec.PageBundle(
                    id = "pg-1",
                    pageIndex = 0,
                    template = PageTemplate.MEDIUM_GRID,
                    pdfPageIndex = -1,
                    widthPx = 1754,
                    heightPx = 2480,
                    updatedAt = 2000L,
                    shapesBlob = ByteArray(0),
                    title = "Fourier Transform Properties",
                    isBookmarked = true,
                ),
                NotebookArchiveCodec.PageBundle(
                    id = "pg-2",
                    pageIndex = 1,
                    template = PageTemplate.MEDIUM_GRID,
                    pdfPageIndex = -1,
                    widthPx = 1754,
                    heightPx = 2480,
                    updatedAt = 2000L,
                    shapesBlob = ByteArray(0),
                    title = "",
                    isBookmarked = false,
                ),
            ),
            images = emptyList(),
            pdfBytes = null,
        )

        val baos = ByteArrayOutputStream()
        NotebookArchiveCodec.writeArchive(bundle, baos)
        val restored = NotebookArchiveCodec.readArchive(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(restored)
        assertEquals(2, restored!!.pages.size)
        assertEquals("Fourier Transform Properties", restored.pages[0].title)
        assertTrue(restored.pages[0].isBookmarked)
        assertEquals("", restored.pages[1].title)
        assertFalse(restored.pages[1].isBookmarked)
    }

    @Test
    fun interleavesHandwrittenLassoHeadingsByPageAndVerticalAnchorOrder() {
        val pages = listOf(
            PageRecord("p0", "nb", 0, PageTemplate.GRID, 1754, 2480, 100L, title = "Lecture 1", isBookmarked = true),
            PageRecord("p1", "nb", 1, PageTemplate.GRID, 1754, 2480, 101L, title = "", isBookmarked = false),
        )
        val headings = listOf(
            PageHeadingRecord("h2", "nb", "p0", "Example 1.2", 1420f, "/tmp/h2.png", 200L),
            PageHeadingRecord("h1", "nb", "p0", "", 420f, "/tmp/h1.png", 201L),
            PageHeadingRecord("h3", "nb", "p1", "Summary", 300f, "/tmp/h3.png", 202L),
            PageHeadingRecord("hOrphan", "nb", "deleted-page", "Ignored", 100f, null, 203L),
        )

        val outline = PageOutlineHelper.buildOutlineEntries(pages, emptyList(), headings)
        assertEquals(4, outline.size)

        // Page 0: Page title first, then handwritten headings ordered top-to-bottom by anchorY (indented level 1)
        assertEquals(PageOutlineHelper.OutlineSource.USER_TITLE, outline[0].source)
        assertEquals("Lecture 1", outline[0].title)
        assertEquals(0, outline[0].level)

        assertEquals(PageOutlineHelper.OutlineSource.HANDWRITTEN_HEADING, outline[1].source)
        assertEquals("h1", outline[1].headingId)
        assertEquals("", outline[1].title)
        assertEquals("/tmp/h1.png", outline[1].previewPath)
        assertEquals(420f, outline[1].anchorY, 0.01f)
        assertEquals(1, outline[1].level)
        assertTrue(outline[1].isBookmarked)

        assertEquals(PageOutlineHelper.OutlineSource.HANDWRITTEN_HEADING, outline[2].source)
        assertEquals("h2", outline[2].headingId)
        assertEquals("Example 1.2", outline[2].title)
        assertEquals(1420f, outline[2].anchorY, 0.01f)
        assertEquals(1, outline[2].level)

        // Page 1 has no page title -> handwritten heading sits at top level 0
        assertEquals(PageOutlineHelper.OutlineSource.HANDWRITTEN_HEADING, outline[3].source)
        assertEquals("h3", outline[3].headingId)
        assertEquals(1, outline[3].pageIndex)
        assertEquals(0, outline[3].level)
    }
}
