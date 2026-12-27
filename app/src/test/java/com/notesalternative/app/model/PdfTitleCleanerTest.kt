package com.notesalternative.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfTitleCleanerTest {

    @Test
    fun `strips Moodle MD5 and hex cache suffixes and prefixes`() {
        val hebrewExercise = "\u05EA\u05E8\u05D2\u05D5\u05DC 2"
        assertEquals(
            hebrewExercise,
            PdfTitleCleaner.cleanImportedPdfTitle("${hebrewExercise}_a3f8c29d1e04b7c6d5e4f3a2b1c09876.pdf"),
        )
        assertEquals(
            hebrewExercise,
            PdfTitleCleaner.cleanImportedPdfTitle("a3f8c29d1e04b7c6d5e4f3a2b1c09876_${hebrewExercise}.pdf"),
        )
        assertEquals(
            "Homework 3",
            PdfTitleCleaner.cleanImportedPdfTitle("Homework_3_a3f8c29d1e04b7c6d5e4f3a2b1c09876 (1).pdf"),
        )
        assertEquals(
            "Lecture 5",
            PdfTitleCleaner.cleanImportedPdfTitle("Lecture_5_1798364002910_c3563439.pdf"),
        )
        assertEquals(
            "Analog Circuits HW3",
            PdfTitleCleaner.cleanImportedPdfTitle("Analog+Circuits+HW3_550e8400-e29b-41d4-a716-446655440000.pdf"),
        )
    }

    @Test
    fun `decodes percent-encoded UTF-8 Moodle filenames and preserves C++ and course codes`() {
        // UTF-8 percent-encoded Hebrew word ("test" in Hebrew: \u05D1\u05D3\u05D9\u05E7\u05D4)
        val hebrewWord = "\u05D1\u05D3\u05D9\u05E7\u05D4"
        assertEquals(
            "$hebrewWord 2026",
            PdfTitleCleaner.cleanImportedPdfTitle("%D7%91%D7%93%D7%99%D7%A7%D7%94+2026_d80a9659.pdf"),
        )
        assertEquals(
            "C++ Notes 2026",
            PdfTitleCleaner.cleanImportedPdfTitle("C++_Notes_2026.pdf"),
        )
        assertEquals(
            "371.1.0341 Tutorial2026",
            PdfTitleCleaner.cleanImportedPdfTitle("371.1.0341_Tutorial2026.pdf"),
        )
        assertEquals(
            "CS2026Fall Lecture 1",
            PdfTitleCleaner.cleanImportedPdfTitle("CS2026Fall_Lecture_1.pdf"),
        )
        assertEquals(
            "Notes cafe2026",
            PdfTitleCleaner.cleanImportedPdfTitle("Notes_cafe2026.pdf"),
        )
    }

    @Test
    fun `preserves pure hash filename instead of returning blank`() {
        assertEquals(
            "a3f8c29d1e04b7c6d5e4f3a2b1c09876",
            PdfTitleCleaner.cleanImportedPdfTitle("a3f8c29d1e04b7c6d5e4f3a2b1c09876.pdf"),
        )
        assertEquals("PDF Document", PdfTitleCleaner.cleanImportedPdfTitle(null))
        assertEquals("PDF Document", PdfTitleCleaner.cleanImportedPdfTitle("   "))
    }
}
