package com.notesalternative.app.model

import java.util.Locale
import kotlin.math.roundToInt

/**
 * User-selectable PDF export sharpness / resolution presets controlling both visual clarity
 * and exported PDF file size, plus a fast pure-Kotlin size estimator for live preview before export.
 */
enum class PdfExportQuality(
    val id: String,
    val label: String,
    val dpiLabel: String,
    val description: String,
    val targetWidthPx: Int,
    val sizeFactor: Float,
    val vectorSimplificationPt: Float,
    val embeddedImageJpegQuality: Int,
    val embeddedImageMaxEdgePx: Int,
) {
    COMPACT(
        id = "compact",
        label = "Compact",
        dpiLabel = "Vector • S",
        description = "Vector ink & PDF text, compact embedded photos",
        targetWidthPx = 826,
        sizeFactor = 0.42f,
        vectorSimplificationPt = 0.28f,
        embeddedImageJpegQuality = 78,
        embeddedImageMaxEdgePx = 1024,
    ),
    STANDARD(
        id = "standard",
        label = "Standard",
        dpiLabel = "Vector • M",
        description = "Crisp vector ink & PDF text, balanced photos",
        targetWidthPx = 1240,
        sizeFactor = 0.65f,
        vectorSimplificationPt = 0.16f,
        embeddedImageJpegQuality = 86,
        embeddedImageMaxEdgePx = 1600,
    ),
    SHARP(
        id = "sharp",
        label = "Sharp",
        dpiLabel = "Vector • L",
        description = "Fine vector curves & high-res embedded images",
        targetWidthPx = 1550,
        sizeFactor = 0.85f,
        vectorSimplificationPt = 0.10f,
        embeddedImageJpegQuality = 92,
        embeddedImageMaxEdgePx = 2200,
    ),
    ULTRA(
        id = "ultra",
        label = "Ultra",
        dpiLabel = "Vector • Max",
        description = "Ultra-fine vector paths & max-detail images",
        targetWidthPx = 1754,
        sizeFactor = 1.00f,
        vectorSimplificationPt = 0.05f,
        embeddedImageJpegQuality = 96,
        embeddedImageMaxEdgePx = 3200,
    ),
    ;

    data class PageComplexityStats(
        val isPdfPage: Boolean,
        val shapesBlobBytes: Int,
        val imageCount: Int,
        val totalImageBytes: Long,
        val sourcePdfShareBytes: Long = 0L,
    )

    fun stepSharper(): PdfExportQuality {
        val all = values()
        return all[(ordinal + 1).coerceAtMost(all.lastIndex)]
    }

    fun stepLessSharp(): PdfExportQuality {
        val all = values()
        return all[(ordinal - 1).coerceAtLeast(0)]
    }

    companion object {
        private const val PDF_OVERHEAD_BYTES = 16_384L
        private const val MIN_ESTIMATED_BYTES = 24_576L

        fun fromId(raw: String?): PdfExportQuality {
            return values().firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: STANDARD
        }

        /**
         * Computes the raster bitmap dimensions for a page exported at [quality],
         * preserving exact page aspect ratio and never upscaling beyond [pageWidthPx].
         */
        fun computeRenderDimensions(
            pageWidthPx: Int,
            pageHeightPx: Int,
            quality: PdfExportQuality,
        ): Pair<Int, Int> {
            val safeW = if (pageWidthPx > 0) pageWidthPx else 1754
            val safeH = if (pageHeightPx > 0) pageHeightPx else 2480
            val renderW = minOf(safeW, quality.targetWidthPx).coerceAtLeast(400)
            val renderH = (renderW.toFloat() * (safeH.toFloat() / safeW.toFloat()))
                .roundToInt()
                .coerceAtLeast(400)
            return renderW to renderH
        }

        /**
         * Estimates the exported vector PDF file size in bytes from lightweight per-page metadata
         * (original PDF size share, vector stroke complexity, and embedded image bytes).
         */
        fun estimatePdfBytes(
            pages: List<PageComplexityStats>,
            quality: PdfExportQuality,
        ): Long {
            if (pages.isEmpty()) return MIN_ESTIMATED_BYTES
            var total = PDF_OVERHEAD_BYTES.toDouble()
            for (p in pages) {
                // Vector handwriting compresses tightly (~0.25x..0.55x of raw TouchPoint blob)
                val vectorInkMax = 2_048L + (p.shapesBlobBytes.toLong() * 55L / 100L)
                val strokeFactor = 0.45 + 0.55 * quality.sizeFactor.toDouble()
                val pdfBase = if (p.isPdfPage) {
                    if (p.sourcePdfShareBytes > 0L) p.sourcePdfShareBytes else 240_000L
                } else {
                    0L
                }
                val imgMax = if (p.imageCount > 0) {
                    (p.imageCount * 48_000L + (p.totalImageBytes * 75L / 100L))
                        .coerceAtMost(p.imageCount * 520_000L)
                } else {
                    0L
                }
                total += pdfBase.toDouble() +
                    vectorInkMax.toDouble() * strokeFactor +
                    imgMax.toDouble() * quality.sizeFactor.toDouble()
            }
            return total.toLong().coerceAtLeast(MIN_ESTIMATED_BYTES)
        }

        fun formatFileSize(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L * 1024L -> "${(safe / 1024L).coerceAtLeast(1L)} KB"
                safe < 10L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
                else -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            }
        }
    }
}
