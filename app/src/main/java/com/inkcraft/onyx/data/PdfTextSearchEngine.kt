package com.inkcraft.onyx.data

import com.inkcraft.onyx.model.PageHeadingRecord
import com.inkcraft.onyx.model.PageRecord
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.Locale

/**
 * Full-text PDF search engine supporting both English and Hebrew (RTL) PDFs via `PDFTextStripper`,
 * plus unified matching across user page titles and Lasso handwritten headings.
 *
 * Key Hebrew/RTL reliability features:
 *  - Strips invisible Unicode BiDi directional control marks and Hebrew niqqud/cantillation marks.
 *  - Matches BOTH logical order and visual-reversed RTL order produced
 *    by many university Word/LaTeX/Moodle PDF generators, automatically restoring readable snippets.
 *  - Caches extracted per-page text per `(pdfPath, lastModified, length)` in a bounded LRU map so
 *    subsequent queries in 150+ page PDFs run in < 5 ms.
 */
object PdfTextSearchEngine {

    enum class MatchSource {
        PDF_TEXT,
        PAGE_TITLE,
        HEADING,
    }

    data class SearchHit(
        val pageIndex: Int,
        val pageId: String,
        val matchCount: Int,
        val snippet: String,
        val source: MatchSource,
        val anchorY: Float = -1f,
    )

    private data class CachedPdfText(
        val lastModified: Long,
        val length: Long,
        val pageTexts: List<String>,
    )

    private const val MAX_CACHED_PDFS = 3
    private const val MAX_PDF_MEMORY_BYTES = 16L * 1024L * 1024L

    private val cacheLock = Any()
    private val textCache = LinkedHashMap<String, CachedPdfText>(4, 0.75f, true)

    fun evictPdf(pdfPath: String?) {
        if (pdfPath.isNullOrBlank()) return
        synchronized(cacheLock) {
            textCache.remove(pdfPath)
        }
    }

    /**
     * Extracts (or retrieves from cache) per-page raw text for [pdfFile].
     * Index `i` corresponds to 0-based `pdfPageIndex = i`.
     */
    fun extractAllPdfPageTexts(
        pdfFile: File,
        isCancelled: (() -> Boolean)? = null,
    ): List<String> {
        if (!pdfFile.exists() || !pdfFile.isFile) return emptyList()
        val key = pdfFile.absolutePath
        val lm = pdfFile.lastModified()
        val len = pdfFile.length()

        synchronized(cacheLock) {
            val cached = textCache[key]
            if (cached != null && cached.lastModified == lm && cached.length == len) {
                return cached.pageTexts
            }
        }

        val extracted = ArrayList<String>()
        val mem = MemoryUsageSetting.setupMixed(MAX_PDF_MEMORY_BYTES)
        PDDocument.load(pdfFile, "", mem).use { doc ->
            if (doc.isEncrypted) {
                doc.isAllSecurityToBeRemoved = true
            }
            val stripper = PDFTextStripper().apply {
                sortByPosition = true
            }
            val count = doc.numberOfPages
            for (p in 1..count) {
                if (isCancelled?.invoke() == true) {
                    return emptyList()
                }
                stripper.startPage = p
                stripper.endPage = p
                val text = runCatching { stripper.getText(doc) }.getOrDefault("")
                extracted += text
            }
        }

        synchronized(cacheLock) {
            textCache[key] = CachedPdfText(lm, len, extracted)
            while (textCache.size > MAX_CACHED_PDFS) {
                val eldestKey = textCache.keys.firstOrNull() ?: break
                textCache.remove(eldestKey)
            }
        }
        return extracted
    }

    /**
     * Searches across all notebook pages: user page titles, handwritten Lasso headings, AND
     * extracted PDF body text (if [pdfFile] is present).
     */
    fun searchNotebook(
        pages: List<PageRecord>,
        headings: List<PageHeadingRecord>,
        pdfFile: File?,
        query: String,
        isCancelled: (() -> Boolean)? = null,
    ): List<SearchHit> {
        val cleanQuery = normalizeForSearch(query)
        if (cleanQuery.isEmpty()) return emptyList()

        val pdfTexts: List<String> = if (pdfFile != null && pdfFile.exists() && pages.any { it.pdfPageIndex >= 0 }) {
            runCatching { extractAllPdfPageTexts(pdfFile, isCancelled) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        if (isCancelled?.invoke() == true) return emptyList()
        return searchNotebookPages(
            pages = pages,
            headings = headings,
            pdfPageTexts = pdfTexts,
            query = cleanQuery,
            isCancelled = isCancelled,
        )
    }

    /**
     * Pure JVM-testable unified matcher combining page titles, Lasso handwritten headings,
     * and pre-extracted per-page PDF body texts (indexed by 0-based `pdfPageIndex`).
     */
    fun searchNotebookPages(
        pages: List<PageRecord>,
        headings: List<PageHeadingRecord>,
        pdfPageTexts: List<String>,
        query: String,
        isCancelled: (() -> Boolean)? = null,
    ): List<SearchHit> {
        val cleanQuery = normalizeForSearch(query)
        if (cleanQuery.isEmpty()) return emptyList()
        val pdfTexts = pdfPageTexts

        val headingsByPage = headings.groupBy { it.pageId }
        val results = ArrayList<SearchHit>()

        for (page in pages.sortedBy { it.pageIndex }) {
            if (isCancelled?.invoke() == true) return emptyList()

            // 1. Check user page title
            if (page.title.isNotBlank()) {
                val titleMatch = matchText(page.title, cleanQuery)
                if (titleMatch != null) {
                    results += SearchHit(
                        pageIndex = page.pageIndex,
                        pageId = page.id,
                        matchCount = titleMatch.count,
                        snippet = titleMatch.snippet,
                        source = MatchSource.PAGE_TITLE,
                    )
                }
            }

            // 2. Check Lasso handwritten headings on this page
            val pageHeadings = headingsByPage[page.id].orEmpty()
            for (h in pageHeadings) {
                val hMatch = matchText(h.title, cleanQuery)
                if (hMatch != null) {
                    results += SearchHit(
                        pageIndex = page.pageIndex,
                        pageId = page.id,
                        matchCount = hMatch.count,
                        snippet = hMatch.snippet,
                        source = MatchSource.HEADING,
                        anchorY = h.anchorY,
                    )
                }
            }

            // 3. Check PDF text for this page
            val pdfIdx = page.pdfPageIndex
            if (pdfIdx in pdfTexts.indices) {
                val bodyMatch = matchText(pdfTexts[pdfIdx], cleanQuery)
                if (bodyMatch != null) {
                    results += SearchHit(
                        pageIndex = page.pageIndex,
                        pageId = page.id,
                        matchCount = bodyMatch.count,
                        snippet = bodyMatch.snippet,
                        source = MatchSource.PDF_TEXT,
                    )
                }
            }
        }
        return results
    }

    data class TextMatch(
        val count: Int,
        val snippet: String,
    )

    /**
     * Pure JVM-testable text matcher handling ASCII case-insensitivity, BiDi/niqqud stripping,
     * and both logical and visual-reversed RTL (Hebrew) PDF glyph order.
     */
    fun matchText(rawText: String, rawQuery: String): TextMatch? {
        val normQuery = normalizeForSearch(rawQuery)
        if (normQuery.isEmpty() || rawText.isBlank()) return null
        val normText = normalizeForSearch(rawText)
        if (normText.isEmpty()) return null

        // Direct logical match first
        val direct = findOccurrences(normText, normQuery, reverseSnippet = false)
        if (direct != null) return direct

        // For RTL/Hebrew queries, also test visual-order variants produced by PDF extractors
        if (containsRtlChars(normQuery)) {
            val reversedFull = normQuery.reversed()
            if (reversedFull != normQuery) {
                val revFullHit = findOccurrences(normText, reversedFull, reverseSnippet = true)
                if (revFullHit != null) return revFullHit
            }
            val perWordReversed = normQuery.split(' ').joinToString(" ") { word ->
                if (containsRtlChars(word)) word.reversed() else word
            }
            if (perWordReversed != normQuery && perWordReversed != reversedFull) {
                val pwHit = findOccurrences(normText, perWordReversed, reverseSnippet = false)
                if (pwHit != null) return pwHit
            }
        }
        return null
    }

    private fun findOccurrences(
        normText: String,
        needle: String,
        reverseSnippet: Boolean,
    ): TextMatch? {
        var idx = normText.indexOf(needle)
        if (idx < 0) return null
        val firstIdx = idx
        var count = 0
        while (idx >= 0) {
            count++
            idx = normText.indexOf(needle, idx + needle.length)
        }
        val radius = 46
        val start = (firstIdx - radius).coerceAtLeast(0)
        val end = (firstIdx + needle.length + radius).coerceAtMost(normText.length)
        var rawSnippet = normText.substring(start, end).trim()
        if (reverseSnippet) {
            rawSnippet = rawSnippet.reversed()
        }
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < normText.length) "…" else ""
        return TextMatch(count = count, snippet = "$prefix$rawSnippet$suffix")
    }

    internal fun normalizeForSearch(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        var prevSpace = true
        for (ch in raw) {
            val code = ch.code
            // Strip BiDi directional formatting chars & Hebrew niqqud/cantillation marks
            if (code in 0x0591..0x05C7 ||
                code == 0x200E || code == 0x200F ||
                code in 0x202A..0x202E ||
                code in 0x2066..0x2069 ||
                code == 0xFEFF
            ) {
                continue
            }
            if (ch.isWhitespace() || code == 0x00A0) {
                if (!prevSpace) {
                    sb.append(' ')
                    prevSpace = true
                }
            } else {
                sb.append(ch.lowercaseChar())
                prevSpace = false
            }
        }
        return sb.toString().trim()
    }

    private fun containsRtlChars(s: String): Boolean {
        for (ch in s) {
            val c = ch.code
            if (c in 0x0590..0x05FF || c in 0x0600..0x06FF) return true
        }
        return false
    }
}
