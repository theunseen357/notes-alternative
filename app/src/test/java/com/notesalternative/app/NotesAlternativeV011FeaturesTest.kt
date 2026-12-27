package com.notesalternative.app

import com.notesalternative.app.data.LibraryBackupManager
import com.notesalternative.app.model.FolderRecord
import com.notesalternative.app.model.LibrarySortOrder
import com.notesalternative.app.model.LibrarySorter
import com.notesalternative.app.model.LibraryViewMode
import com.notesalternative.app.model.NotebookRecord
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.ShapeLayerOrder
import com.notesalternative.app.net.LocalQrPdfServer
import com.notesalternative.app.pen.data.ShapeFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NotesAlternativeV011FeaturesTest {

    @Test
    fun highlighterBehindInkPartitionsMarkersBeforeRegularPensStably() {
        val input = listOf(
            ShapeFactory.SHAPE_BRUSH_SCRIBBLE,
            ShapeFactory.SHAPE_MARKER_SCRIBBLE,
            ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
            ShapeFactory.SHAPE_MARKER_SCRIBBLE,
            ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE,
        )
        val ordered = ShapeLayerOrder.orderShapeTypes(input)
        assertEquals(
            listOf(
                ShapeFactory.SHAPE_MARKER_SCRIBBLE,
                ShapeFactory.SHAPE_MARKER_SCRIBBLE,
                ShapeFactory.SHAPE_BRUSH_SCRIBBLE,
                ShapeFactory.SHAPE_PENCIL_SCRIBBLE,
                ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE,
            ),
            ordered,
        )
    }

    @Test
    fun wideMarkerDirtyPaddingPreventsEdgeClippingAt300Ppi() {
        // 8 mm marker at 300 PPI = 94.5 px wide (half-width = 47.25 px, diagonal chisel > 66 px)
        val width8mmPx = 8f * 300f / 25.4f
        val markerPad = ShapeLayerOrder.strokeDirtyPaddingPx(width8mmPx, isHighlighter = true)
        assertTrue("8mm marker pad ($markerPad) must easily exceed full half-width + chisel cap", markerPad >= 95f)

        // Thin 0.35 mm pen (~4.1 px) stays compact for fast partial refresh
        val thinPenPad = ShapeLayerOrder.strokeDirtyPaddingPx(4.1f, isHighlighter = false)
        assertTrue("Thin pen pad should stay compact", thinPenPad in 14f..24f)

        // Non-finite / zero safety
        assertEquals(28f, ShapeLayerOrder.strokeDirtyPaddingPx(Float.NaN, isHighlighter = true), 0.01f)
        assertEquals(16f, ShapeLayerOrder.strokeDirtyPaddingPx(-5f, isHighlighter = false), 0.01f)
    }

    @Test
    fun librarySortOrdersExcludePageCountAndSortNotebooksCorrectly() {
        assertEquals(5, LibrarySortOrder.values().size)
        val a = NotebookRecord("1", null, "Calculus", PageTemplate.GRID, createdAt = 100L, updatedAt = 300L, pageCount = 12)
        val b = NotebookRecord("2", null, "analog Circuits", PageTemplate.LINED, createdAt = 200L, updatedAt = 100L, pageCount = 3)
        val c = NotebookRecord("3", null, "Signals", PageTemplate.BLANK, createdAt = 300L, updatedAt = 200L, pageCount = 99)
        val list = listOf(a, b, c)

        assertEquals(listOf("1", "3", "2"), LibrarySorter.sortNotebooks(list, LibrarySortOrder.MODIFIED_DESC).map { it.id })
        assertEquals(listOf("2", "3", "1"), LibrarySorter.sortNotebooks(list, LibrarySortOrder.MODIFIED_ASC).map { it.id })
        assertEquals(listOf("2", "1", "3"), LibrarySorter.sortNotebooks(list, LibrarySortOrder.NAME_ASC).map { it.id })
        assertEquals(listOf("3", "1", "2"), LibrarySorter.sortNotebooks(list, LibrarySortOrder.NAME_DESC).map { it.id })
        assertEquals(listOf("3", "2", "1"), LibrarySorter.sortNotebooks(list, LibrarySortOrder.CREATED_DESC).map { it.id })

        val f1 = FolderRecord("f1", "Signals", createdAt = 100L)
        val f2 = FolderRecord("f2", "Algebra", createdAt = 200L)
        assertEquals(listOf("f2", "f1"), LibrarySorter.sortFolders(listOf(f1, f2), LibrarySortOrder.NAME_ASC).map { it.id })
        assertEquals(listOf("f1", "f2"), LibrarySorter.sortFolders(listOf(f1, f2), LibrarySortOrder.NAME_DESC).map { it.id })
    }

    @Test
    fun libraryViewModeSpanCountsScaleProperlyForGo103() {
        val go103WidthDp = 1860f / 2.156f // ~862dp at Large scale
        assertEquals(1, LibrarySorter.computeSpanCount(go103WidthDp, LibraryViewMode.LIST))
        val largeSpan = LibrarySorter.computeSpanCount(go103WidthDp, LibraryViewMode.LARGE_GRID)
        val compactSpan = LibrarySorter.computeSpanCount(go103WidthDp, LibraryViewMode.COMPACT_GRID)
        assertTrue(largeSpan in 3..4)
        assertTrue(compactSpan > largeSpan)
    }

    @Test
    fun localQrPdfServerServesAuthorizedPdfAndRejectsUnauthorizedPaths() {
        val tmpPdf = File.createTempFile("inkcraft_qr_test_", ".pdf")
        val payload = "%PDF-1.4\n%InkCraft Test Payload\n%%EOF\n".toByteArray(Charsets.US_ASCII)
        tmpPdf.writeBytes(payload)

        val downloadedLatch = CountDownLatch(1)
        val server = LocalQrPdfServer(tmpPdf, "EE Lab 4") { count ->
            if (count == 1) downloadedLatch.countDown()
        }
        try {
            val urlStr = server.start(overrideHostIp = "127.0.0.1")
            assertTrue(urlStr.startsWith("http://127.0.0.1:"))
            assertTrue(urlStr.endsWith("/EE%20Lab%204.pdf"))

            // 1. Unauthorized path returns 404
            val badConn = URL("http://127.0.0.1:${server.port}/dl/wrongtoken/EE%20Lab%204.pdf").openConnection() as HttpURLConnection
            assertEquals(404, badConn.responseCode)
            badConn.disconnect()

            // 2. Authorized tokenized URL streams exact PDF bytes + RFC 5987 Content-Disposition
            val okConn = URL(urlStr).openConnection() as HttpURLConnection
            assertEquals(200, okConn.responseCode)
            assertEquals("application/pdf", okConn.contentType)
            val disp = okConn.getHeaderField("Content-Disposition")
            assertTrue("Expected RFC 5987 filename*", disp.contains("filename*=UTF-8''EE%20Lab%204.pdf"))
            val received = okConn.inputStream.readBytes()
            okConn.disconnect()
            assertArrayEquals(payload, received)
            assertTrue(downloadedLatch.await(3, TimeUnit.SECONDS))
        } finally {
            server.close()
            tmpPdf.delete()
        }
    }

    @Test
    fun localQrPdfServerPreservesUnicodeHebrewFilenamesWithRfc5987Header() {
        // "test <Hebrew word> 123"
        val mixedTitle = "test \u05D1\u05D3\u05D9\u05E7\u05D4 123"
        assertEquals("$mixedTitle.pdf", LocalQrPdfServer.sanitizePdfName(mixedTitle))
        assertEquals("$mixedTitle.pdf", LocalQrPdfServer.sanitizePdfName("$mixedTitle.pdf"))

        val pureUnicode = "\u05DE\u05D2\u05D1\u05E8\u05D9 \u05E9\u05E8\u05EA"
        assertEquals("$pureUnicode.pdf", LocalQrPdfServer.sanitizePdfName(pureUnicode))

        val mixedDisp = LocalQrPdfServer.buildContentDispositionHeader(mixedTitle)
        assertTrue(mixedDisp.contains("filename*=UTF-8''test%20%D7%91%D7%93%D7%99%D7%A7%D7%94%20123.pdf"))

        val pureDisp = LocalQrPdfServer.buildContentDispositionHeader(pureUnicode)
        assertTrue(pureDisp.contains("filename=\"Notes_Alternative.pdf\""))
        assertTrue(pureDisp.contains("filename*=UTF-8''%D7%9E%D7%92%D7%91%D7%A8%D7%99%20%D7%A9%D7%A8%D7%AA.pdf"))

        val tmpPdf = File.createTempFile("inkcraft_qr_unicode_", ".pdf")
        val payload = "%PDF-1.4\n%%EOF\n".toByteArray(Charsets.US_ASCII)
        tmpPdf.writeBytes(payload)
        val server = LocalQrPdfServer(tmpPdf, mixedTitle)
        try {
            val urlStr = server.start(overrideHostIp = "127.0.0.1")
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            assertEquals(200, conn.responseCode)
            assertEquals(mixedDisp, conn.getHeaderField("Content-Disposition"))
            assertArrayEquals(payload, conn.inputStream.readBytes())
            conn.disconnect()
        } finally {
            server.close()
            tmpPdf.delete()
        }
    }

    @Test
    fun backupSqliteHeaderValidationRejectsCorruptFiles() {
        val valid = File.createTempFile("valid_db_", ".db")
        val corrupt = File.createTempFile("corrupt_db_", ".db")
        try {
            valid.writeBytes("SQLite format 3\u0000extra_pages_here".toByteArray(Charsets.US_ASCII))
            corrupt.writeBytes("not a sqlite database file".toByteArray(Charsets.US_ASCII))
            assertTrue(LibraryBackupManager.hasValidSqliteHeader(valid))
            assertFalse(LibraryBackupManager.hasValidSqliteHeader(corrupt))
        } finally {
            valid.delete()
            corrupt.delete()
        }
    }
}
