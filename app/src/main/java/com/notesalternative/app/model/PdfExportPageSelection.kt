package com.notesalternative.app.model

import com.notesalternative.app.data.PdfBoxVectorExporter

/**
 * Pure-Kotlin helper for PDF Export page subset selection, compact range formatting/parsing,
 * and remapping notebook Outline headings + Bookmarks to exported PDF page indices.
 */
object PdfExportPageSelection {

    /**
     * Parses a human-friendly 1-based page range string such as `"1, 3-5, 8"` into a sorted set
     * of valid 0-based indices within `[0, totalPages - 1]`.
     */
    fun parsePageRangeInput(raw: String, totalPages: Int): Set<Int> {
        if (totalPages <= 0 || raw.isBlank()) return emptySet()
        val out = LinkedHashSet<Int>()
        val tokens = raw.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        for (tok in tokens) {
            val dashIdx = tok.indexOfFirst { it == '-' || it == '–' || it == '—' }
            if (dashIdx > 0 && dashIdx < tok.lastIndex) {
                val a = tok.substring(0, dashIdx).trim().toIntOrNull()
                val b = tok.substring(dashIdx + 1).trim().toIntOrNull()
                if (a != null && b != null) {
                    val start = minOf(a, b).coerceIn(1, totalPages)
                    val end = maxOf(a, b).coerceIn(1, totalPages)
                    for (p in start..end) {
                        out += (p - 1)
                    }
                }
            } else {
                val single = tok.toIntOrNull()
                if (single != null && single in 1..totalPages) {
                    out += (single - 1)
                }
            }
        }
        return out.sorted().toCollection(LinkedHashSet())
    }

    /**
     * Formats a compact human-readable summary of selected 0-based page indices, e.g.:
     *  - `null` or all pages -> `"All 12 pages"`
     *  - `{1, 3, 4, 5}` -> `"4 of 12 pages (p. 2, 4–6)"`
     */
    fun formatSelectionSummary(selectedIndices: Set<Int>?, totalPages: Int): String {
        val safeTotal = totalPages.coerceAtLeast(1)
        if (selectedIndices == null || selectedIndices.size >= safeTotal) {
            return if (safeTotal == 1) "All (1 page)" else "All $safeTotal pages"
        }
        val valid = selectedIndices.filter { it in 0 until safeTotal }.sorted()
        if (valid.isEmpty()) {
            return if (safeTotal == 1) "All (1 page)" else "All $safeTotal pages"
        }
        val ranges = mutableListOf<String>()
        var runStart = valid[0]
        var runPrev = valid[0]
        for (i in 1 until valid.size) {
            val cur = valid[i]
            if (cur == runPrev + 1) {
                runPrev = cur
            } else {
                ranges += if (runStart == runPrev) "${runStart + 1}" else "${runStart + 1}–${runPrev + 1}"
                runStart = cur
                runPrev = cur
            }
        }
        ranges += if (runStart == runPrev) "${runStart + 1}" else "${runStart + 1}–${runPrev + 1}"
        val rangeStr = if (ranges.size <= 4) {
            ranges.joinToString(", ")
        } else {
            ranges.take(3).joinToString(", ") + ", …"
        }
        return "${valid.size} of $safeTotal pages (p. $rangeStr)"
    }

    /**
     * Filters [allPages] by [selectedPageIndices] (preserving notebook page order).
     * Returns all pages if [selectedPageIndices] is null or matches nothing.
     */
    fun filterSelectedPages(
        allPages: List<PageRecord>,
        selectedPageIndices: Set<Int>?,
    ): List<PageRecord> {
        if (selectedPageIndices.isNullOrEmpty() || allPages.isEmpty()) return allPages
        val filtered = allPages.filterIndexed { idx, _ -> idx in selectedPageIndices }
        return if (filtered.isEmpty()) allPages else filtered
    }

    /**
     * Builds PDF Bookmark items (`/Outlines`) for [exportedPages] from user page titles, Lasso
     * handwritten headings, embedded source PDF TOC entries, and starred bookmarks — remapped
     * cleanly to 0-based indices inside [exportedPages].
     */
    fun buildExportBookmarks(
        exportedPages: List<PageRecord>,
        pdfOutlineRaw: List<PageOutlineHelper.PdfOutlineRawItem>,
        headings: List<PageHeadingRecord>,
    ): List<PdfBoxVectorExporter.PdfBookmarkItem> {
        if (exportedPages.isEmpty()) return emptyList()
        val exportedIndexByPageId = HashMap<String, Int>(exportedPages.size)
        val exportedIndexByOrigPageIndex = HashMap<Int, Int>(exportedPages.size)
        val remappedPages = exportedPages.mapIndexed { outIdx, p ->
            exportedIndexByPageId[p.id] = outIdx
            exportedIndexByOrigPageIndex[p.pageIndex] = outIdx
            p.copy(pageIndex = outIdx)
        }

        val filteredHeadings = headings.filter { it.pageId in exportedIndexByPageId }
        val entries = PageOutlineHelper.buildOutlineEntries(
            pages = remappedPages,
            pdfOutlineRaw = pdfOutlineRaw,
            headings = filteredHeadings,
        )

        val out = ArrayList<PdfBoxVectorExporter.PdfBookmarkItem>(entries.size + 4)
        val coveredExportIndices = HashSet<Int>()
        for (e in entries) {
            val targetIdx = e.pageId?.let { exportedIndexByPageId[it] } ?: e.pageIndex
            if (targetIdx !in exportedPages.indices) continue
            val cleanTitle = e.title.trim().ifBlank {
                if (e.source == PageOutlineHelper.OutlineSource.HANDWRITTEN_HEADING) {
                    "Heading (Page ${targetIdx + 1})"
                } else {
                    ""
                }
            }
            if (cleanTitle.isBlank()) continue
            out += PdfBoxVectorExporter.PdfBookmarkItem(
                title = cleanTitle,
                targetPageIndex = targetIdx,
                level = e.level,
            )
            coveredExportIndices += targetIdx
        }

        // Also include starred bookmarked pages that had no explicit title
        for ((outIdx, p) in exportedPages.withIndex()) {
            if (p.isBookmarked && outIdx !in coveredExportIndices) {
                out += PdfBoxVectorExporter.PdfBookmarkItem(
                    title = "★ Page ${p.pageIndex + 1}",
                    targetPageIndex = outIdx,
                    level = 0,
                )
            }
        }
        return out
    }
}
