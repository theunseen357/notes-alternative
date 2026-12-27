package com.notesalternative.app

import com.notesalternative.app.data.NotebookArchiveCodec
import com.notesalternative.app.data.StorageSettings
import com.notesalternative.app.model.PageTemplate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class StorageAndArchiveTest {

    @Test
    fun formatsSafTreeUrisCleanlyForUserDisplay() {
        assertEquals(
            "App Storage (Default)",
            StorageSettings.formatTreeUriForDisplay(null),
        )
        assertEquals(
            "Internal Storage / Documents/InkCraft",
            StorageSettings.formatTreeUriForDisplay(
                "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FInkCraft",
            ),
        )
        assertEquals(
            "Internal Storage (Root)",
            StorageSettings.formatTreeUriForDisplay(
                "content://com.android.externalstorage.documents/tree/primary%3A",
            ),
        )
        assertEquals(
            "External (ABCD-1234) / Notes/PDFs",
            StorageSettings.formatTreeUriForDisplay(
                "content://com.android.externalstorage.documents/tree/ABCD-1234%3ANotes%2FPDFs",
            ),
        )
    }

    @Test
    fun parsesSafTreeUrisIntoClearFolderCards() {
        val defaultCard = StorageSettings.parseTreeUriForCard(
            uriString = null,
            defaultFolderName = "Notes Alternative",
            defaultFullPath = "Internal Storage \u203A Documents \u203A Notes Alternative",
        )
        assertEquals(false, defaultCard.isCustom)
        assertEquals("Default", defaultCard.badgeText)
        assertEquals("Notes Alternative", defaultCard.folderName)
        assertEquals("Internal Storage \u203A Documents \u203A Notes Alternative", defaultCard.fullPath)

        val nestedCard = StorageSettings.parseTreeUriForCard(
            uriString = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FUniversity%2FMy%20Notebooks",
            defaultFolderName = "App Internal Storage",
            defaultFullPath = "Default",
        )
        assertEquals(true, nestedCard.isCustom)
        assertEquals("Custom", nestedCard.badgeText)
        assertEquals("My Notebooks", nestedCard.folderName)
        assertEquals("Internal Storage \u203A Documents \u203A University \u203A My Notebooks", nestedCard.fullPath)

        val rootCard = StorageSettings.parseTreeUriForCard(
            uriString = "content://com.android.externalstorage.documents/tree/primary%3A",
            defaultFolderName = "App Internal Storage",
            defaultFullPath = "Default",
        )
        assertEquals(true, rootCard.isCustom)
        assertEquals("Internal Storage (Root)", rootCard.folderName)
        assertEquals("Internal Storage", rootCard.fullPath)

        val sdCard = StorageSettings.parseTreeUriForCard(
            uriString = "content://com.android.externalstorage.documents/tree/ABCD-1234%3ABackups%2FPDFs",
            defaultFolderName = "Notes Alternative",
            defaultFullPath = "Default",
        )
        assertEquals(true, sdCard.isCustom)
        assertEquals("PDFs", sdCard.folderName)
        assertEquals("External (ABCD-1234) \u203A Backups \u203A PDFs", sdCard.fullPath)

        assertEquals("Documents/Notes Alternative/Backups/", StorageSettings.buildDefaultBackupRelativePath())
    }

    @Test
    fun roundTripsCompleteNotebookArchiveWithPagesImagesAndPdf() {
        val sampleShapeBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val sampleImgBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
        val samplePdfBytes = "%PDF-1.4\n%%EOF".toByteArray(Charsets.UTF_8)

        val original = NotebookArchiveCodec.NotebookBundle(
            id = "nb-12345678-aaaa-bbbb-cccc-ddddeeeeffff",
            title = "Linear Algebra HW 3",
            folderName = "Math 2026",
            defaultTemplate = PageTemplate.GRID,
            createdAt = 1700000000000L,
            updatedAt = 1700000123456L,
            pages = listOf(
                NotebookArchiveCodec.PageBundle(
                    id = "page-1",
                    pageIndex = 0,
                    template = PageTemplate.GRID,
                    pdfPageIndex = 0,
                    widthPx = 1860,
                    heightPx = 2480,
                    updatedAt = 1700000100000L,
                    shapesBlob = sampleShapeBytes,
                ),
            ),
            images = listOf(
                NotebookArchiveCodec.ImageBundle(
                    id = "img-1",
                    pageId = "page-1",
                    entryName = "img-1.png",
                    x = 120.5f,
                    y = 240.25f,
                    width = 600f,
                    height = 420f,
                    zOrder = 0,
                    fileBytes = sampleImgBytes,
                ),
            ),
            pdfBytes = samplePdfBytes,
        )

        val out = ByteArrayOutputStream()
        NotebookArchiveCodec.writeArchive(original, out)
        val restored = NotebookArchiveCodec.readArchive(ByteArrayInputStream(out.toByteArray()))

        assertNotNull(restored)
        assertEquals(original.id, restored!!.id)
        assertEquals(original.title, restored.title)
        assertEquals(original.folderName, restored.folderName)
        assertEquals(original.defaultTemplate, restored.defaultTemplate)
        assertEquals(1, restored.pages.size)
        assertArrayEquals(sampleShapeBytes, restored.pages[0].shapesBlob)
        assertEquals(1, restored.images.size)
        assertArrayEquals(sampleImgBytes, restored.images[0].fileBytes)
        assertEquals(120.5f, restored.images[0].x, 0.01f)
        assertNotNull(restored.pdfBytes)
        assertArrayEquals(samplePdfBytes, restored.pdfBytes)

        val fileName = NotebookArchiveCodec.archiveFileName(original.title)
        assertEquals("Linear Algebra HW 3.notesalt", fileName)
        assertEquals("test.notesalt", NotebookArchiveCodec.archiveFileName("test"))
        assertEquals("test (2).notesalt", NotebookArchiveCodec.archiveFileName("test", 2))
        assertEquals("HW 3 Part A.notesalt", NotebookArchiveCodec.archiveFileName("HW 3 / Part: A?"))
        // Verify Unicode / Hebrew titles and folder names are preserved cleanly without random suffixes
        val hebrewTitle = "\u05E9\u05D3\u05D5\u05EA \u05D7\u05E9\u05DE\u05DC"
        assertEquals("$hebrewTitle.notesalt", NotebookArchiveCodec.archiveFileName(hebrewTitle))
        assertEquals(hebrewTitle, NotebookArchiveCodec.cleanFolderName("  $hebrewTitle  "))
        assertEquals(null, NotebookArchiveCodec.cleanFolderName("   "))

        val legacySuffixes = NotebookArchiveCodec.legacyIdSuffixes(original.id)
        assertEquals(2, legacySuffixes.size)
        assertTrue(legacySuffixes.any { it.endsWith(".notesalt") })
        assertTrue(legacySuffixes.any { it.endsWith(".inkcraft") })
        assertTrue(NotebookArchiveCodec.isArchiveFileName("Circuits.notesalt"))
        assertTrue(NotebookArchiveCodec.isArchiveFileName("Circuits__nb123456.inkcraft"))
        assertTrue(!NotebookArchiveCodec.isArchiveFileName("Circuits.pdf"))
    }

    @Test
    fun buildsFolderStructuredDefaultPublicPdfRelativePaths() {
        assertEquals(
            "Documents/Notes Alternative/",
            StorageSettings.buildDefaultPdfRelativePath(null),
        )
        assertEquals(
            "Documents/Notes Alternative/",
            StorageSettings.buildDefaultPdfRelativePath("   "),
        )
        assertEquals(
            "Documents/Notes Alternative/Signals 2026/",
            StorageSettings.buildDefaultPdfRelativePath("Signals 2026"),
        )
        assertEquals(
            "Documents/Notes Alternative/Math A B/",
            StorageSettings.buildDefaultPdfRelativePath("Math: A? B*"),
        )
        assertEquals(
            "Documents/Notes Alternative/School/Year 1/Math A/",
            StorageSettings.buildDefaultPdfRelativePath("School / Year 1 / Math: A?"),
        )
        val hebrewFolder = "\u05D7\u05D3\u05D5\u05D5\u05D0 2"
        assertEquals(
            "Documents/Notes Alternative/$hebrewFolder/",
            StorageSettings.buildDefaultPdfRelativePath(hebrewFolder),
        )
        assertEquals(
            "Documents/Notes Alternative/School/$hebrewFolder/",
            StorageSettings.buildDefaultPdfRelativePath("School/$hebrewFolder"),
        )
    }
}
