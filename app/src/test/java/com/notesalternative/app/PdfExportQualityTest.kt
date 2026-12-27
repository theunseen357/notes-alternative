package com.notesalternative.app

import com.notesalternative.app.model.PdfExportQuality
import com.notesalternative.app.model.PdfExportQuality.PageComplexityStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfExportQualityTest {

    @Test
    fun renderDimensionsPreserveIsoA4AspectRatioAcrossAllPresets() {
        val compact = PdfExportQuality.computeRenderDimensions(1754, 2480, PdfExportQuality.COMPACT)
        val standard = PdfExportQuality.computeRenderDimensions(1754, 2480, PdfExportQuality.STANDARD)
        val sharp = PdfExportQuality.computeRenderDimensions(1754, 2480, PdfExportQuality.SHARP)
        val ultra = PdfExportQuality.computeRenderDimensions(1754, 2480, PdfExportQuality.ULTRA)

        assertEquals(826 to 1168, compact)
        assertEquals(1240 to 1753, standard)
        assertEquals(1550 to 2192, sharp)
        assertEquals(1754 to 2480, ultra)

        // Never upscales a smaller source page beyond its original width
        val small = PdfExportQuality.computeRenderDimensions(1000, 1414, PdfExportQuality.ULTRA)
        assertEquals(1000 to 1414, small)
    }

    @Test
    fun estimatedSizeIncreasesMonotonicallyWithSharpnessAndPageComplexity() {
        val lightPages = List(10) {
            PageComplexityStats(isPdfPage = false, shapesBlobBytes = 12_000, imageCount = 0, totalImageBytes = 0L)
        }
        val compactBytes = PdfExportQuality.estimatePdfBytes(lightPages, PdfExportQuality.COMPACT)
        val standardBytes = PdfExportQuality.estimatePdfBytes(lightPages, PdfExportQuality.STANDARD)
        val sharpBytes = PdfExportQuality.estimatePdfBytes(lightPages, PdfExportQuality.SHARP)
        val ultraBytes = PdfExportQuality.estimatePdfBytes(lightPages, PdfExportQuality.ULTRA)

        assertTrue(compactBytes < standardBytes)
        assertTrue(standardBytes < sharpBytes)
        assertTrue(sharpBytes < ultraBytes)

        val heavyPdfPages = List(10) {
            PageComplexityStats(isPdfPage = true, shapesBlobBytes = 40_000, imageCount = 1, totalImageBytes = 120_000L)
        }
        val heavyStandard = PdfExportQuality.estimatePdfBytes(heavyPdfPages, PdfExportQuality.STANDARD)
        assertTrue(heavyStandard > standardBytes * 2)
    }

    @Test
    fun stepperAndFormattingWorkCleanly() {
        assertEquals(PdfExportQuality.COMPACT, PdfExportQuality.COMPACT.stepLessSharp())
        assertEquals(PdfExportQuality.STANDARD, PdfExportQuality.COMPACT.stepSharper())
        assertEquals(PdfExportQuality.SHARP, PdfExportQuality.STANDARD.stepSharper())
        assertEquals(PdfExportQuality.ULTRA, PdfExportQuality.SHARP.stepSharper())
        assertEquals(PdfExportQuality.ULTRA, PdfExportQuality.ULTRA.stepSharper())
        assertEquals(PdfExportQuality.SHARP, PdfExportQuality.ULTRA.stepLessSharp())

        assertEquals(PdfExportQuality.STANDARD, PdfExportQuality.fromId("unknown"))
        assertEquals(PdfExportQuality.ULTRA, PdfExportQuality.fromId("ultra"))
        assertEquals("420 KB", PdfExportQuality.formatFileSize(420L * 1024L))
        assertEquals("2.5 MB", PdfExportQuality.formatFileSize((2.5 * 1024 * 1024).toLong()))
    }
}
