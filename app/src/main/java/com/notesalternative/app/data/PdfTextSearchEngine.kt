package com.notesalternative.app.data

import com.notesalternative.app.model.PageHeadingRecord
import com.notesalternative.app.model.PageRecord
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.StringWriter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Full-text PDF search engine supporting both English and Hebrew (RTL) PDFs via `PDFTextStripper`,
 * plus unified matching across user page titles and Lasso handwritten headings — WITH exact
 * normalized bounding boxes (`MatchBox`) so the Search tab renders crisp highlight overlays
 * directly on each page preview showing WHERE every match sits on the page.
 *
 * Key Hebrew/RTL reliability features:
 *  - Strips invisible Unicode BiDi directional control marks and Hebrew niqqud/cantillation marks.
 *  - Matches BOTH logical order and visual-reversed RTL order produced
 *    by many university Word/LaTeX/Moodle PDF generators, automatically restoring readable snippets.
 *  - Two-phase caching: caches lightweight per-page text in an LRU map for < 5 ms queries across
 *    150+ page PDFs, and runs glyph-position extraction ONLY on matching pages.
 */
object PdfTextSearchEngine {

    enum class MatchSource {
        PDF_TEXT,
        HANDWRITING,
        PAGE_TITLE,
        HEADING,
    }

    /**
     * Normalized match rectangle in `[0f..1f]` coordinates.
     * When [pageAspect] > 0 (width / height of the source PDF page), consumers map into an
     * aspect-fitted A4 canvas/thumbnail rect so even landscape slides highlight pixel-accurately.
     * When [pageAspect] <= 0, coordinates are already in target canvas/thumbnail space.
     */
    data class MatchBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val pageAspect: Float = 0f,
    )

    /** Lightweight normalized glyph bounding box extracted from PDFBox `TextPosition`. */
    data class GlyphBox(
        val text: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )

    data class SearchHit(
        val pageIndex: Int,
        val pageId: String,
        val matchCount: Int,
        val snippet: String,
        val source: MatchSource,
        val anchorY: Float = -1f,
        val matchBoxes: List<MatchBox> = emptyList(),
    )

    private data class CachedPdfText(
        val lastModified: Long,
        val length: Long,
        val pageTexts: List<String>,
    )

    private data class ExtractedPageGlyphs(
        val pageAspect: Float,
        val glyphs: List<GlyphBox>,
    )

    private const val MAX_CACHED_PDFS = 3
    private const val MAX_PDF_MEMORY_BYTES = 16L * 1024L * 1024L
    private const val MAX_BOXES_PER_PAGE = 14

    private val cacheLock = Any()
    private val textCache = LinkedHashMap<String, CachedPdfText>(4, 0.75f, true)

    fun evictPdf(pdfPath: String?) {
        if (pdfPath.isNullOrBlank()) return
        synchronized(cacheLock) {
            textCache.remove(pdfPath)
        }
    }

    /**
     * Maps a [MatchBox] into target canvas/thumbnail pixel coordinates `[left, top, right, bottom]`
     * accounting for aspect-fit centering when the source PDF page aspect differs from A4.
     */
    fun projectBoxToCanvas(
        box: MatchBox,
        canvasWidth: Float,
        canvasHeight: Float,
    ): FloatArray {
        val safeW = canvasWidth.coerceAtLeast(1f)
        val safeH = canvasHeight.coerceAtLeast(1f)
        val drawW: Float
        val drawH: Float
        val ox: Float
        val oy: Float
        if (box.pageAspect > 0.01f) {
            val scale = min(safeW / box.pageAspect, safeH)
            drawW = box.pageAspect * scale
            drawH = scale
            ox = (safeW - drawW) * 0.5f
            oy = (safeH - drawH) * 0.5f
        } else {
            drawW = safeW
            drawH = safeH
            ox = 0f
            oy = 0f
        }
        return floatArrayOf(
            (ox + box.left * drawW).coerceIn(0f, safeW),
            (oy + box.top * drawH).coerceIn(0f, safeH),
            (ox + box.right * drawW).coerceIn(0f, safeW),
            (oy + box.bottom * drawH).coerceIn(0f, safeH),
        )
    }

    /** Human-readable vertical location tag (`"Top"`, `"Middle"`, `"Bottom"`) for the first match. */
    fun describeVerticalPosition(boxes: List<MatchBox>): String? {
        val first = boxes.firstOrNull() ?: return null
        val cy = (first.top + first.bottom) * 0.5f
        return when {
            cy < 0.34f -> "Top"
            cy < 0.67f -> "Middle"
            else -> "Bottom"
        }
    }

    /**
     * Merges multiple [SearchHit] entries pointing to the same notebook page (e.g. a PDF body match
     * plus a page title or Lasso heading match on the same page) into one combined visual preview
     * entry containing all highlight [MatchBox]es for that page.
     */
    fun mergeHitsByPage(hits: List<SearchHit>): List<SearchHit> {
        if (hits.size <= 1) return hits
        val grouped = LinkedHashMap<Int, MutableList<SearchHit>>(hits.size)
        for (hit in hits) {
            grouped.getOrPut(hit.pageIndex) { ArrayList(2) }.add(hit)
        }
        val merged = ArrayList<SearchHit>(grouped.size)
        for ((_, pageHits) in grouped) {
            if (pageHits.size == 1) {
                merged += pageHits[0]
            } else {
                val primary = pageHits.firstOrNull { it.source == MatchSource.PDF_TEXT } ?: pageHits[0]
                val totalMatches = pageHits.sumOf { it.matchCount }
                val combinedBoxes = ArrayList<MatchBox>()
                for (h in pageHits) {
                    for (b in h.matchBoxes) {
                        if (combinedBoxes.size < MAX_BOXES_PER_PAGE) {
                            combinedBoxes += b
                        }
                    }
                }
                val bestAnchorY = pageHits
                    .mapNotNull { it.anchorY.takeIf { y -> y >= 0f } }
                    .minOrNull() ?: -1f
                merged += primary.copy(
                    matchCount = totalMatches,
                    anchorY = bestAnchorY,
                    matchBoxes = combinedBoxes,
                )
            }
        }
        return merged.sortedBy { it.pageIndex }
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
     * extracted PDF body text (with exact normalized highlight bounding boxes on matching PDF pages).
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

        val baseHits = searchNotebookPages(
            pages = pages,
            headings = headings,
            pdfPageTexts = pdfTexts,
            query = cleanQuery,
            isCancelled = isCancelled,
        )
        if (baseHits.isEmpty() || pdfFile == null || !pdfFile.exists() || isCancelled?.invoke() == true) {
            return baseHits
        }

        // Phase 2: extract exact glyph coordinates ONLY for matching PDF pages!
        val pageById = pages.associateBy { it.id }
        val matchingPdfIndices = baseHits
            .filter { it.source == MatchSource.PDF_TEXT }
            .mapNotNull { pageById[it.pageId]?.pdfPageIndex?.takeIf { idx -> idx >= 0 } }
            .toCollection(LinkedHashSet())
        if (matchingPdfIndices.isEmpty()) return baseHits

        val boxesByPdfPage = runCatching {
            extractMatchBoxesForPdfPages(pdfFile, matchingPdfIndices, cleanQuery, isCancelled)
        }.getOrDefault(emptyMap())
        if (isCancelled?.invoke() == true) return emptyList()

        return baseHits.map { hit ->
            if (hit.source != MatchSource.PDF_TEXT) {
                hit
            } else {
                val pdfIdx = pageById[hit.pageId]?.pdfPageIndex ?: -1
                val boxes = boxesByPdfPage[pdfIdx].orEmpty()
                val pageRec = pageById[hit.pageId]
                val pageW = (pageRec?.widthPx?.takeIf { it > 0 } ?: 1754).toFloat()
                val pageH = (pageRec?.heightPx?.takeIf { it > 0 } ?: 2480).toFloat()
                val firstAnchorY = if (boxes.isNotEmpty()) {
                    projectBoxToCanvas(boxes.first(), pageW, pageH)[1].coerceAtLeast(0f)
                } else {
                    hit.anchorY
                }
                hit.copy(matchBoxes = boxes, anchorY = firstAnchorY)
            }
        }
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
            val effPageH = page.heightPx.takeIf { it > 0 }?.toFloat() ?: 2480f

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
                        matchBoxes = listOf(MatchBox(0.06f, 0.02f, 0.94f, 0.08f, pageAspect = 0f)),
                    )
                }
            }

            // 2. Check Lasso handwritten headings on this page
            val pageHeadings = headingsByPage[page.id].orEmpty()
            for (h in pageHeadings) {
                val hMatch = matchText(h.title, cleanQuery)
                if (hMatch != null) {
                    val yFrac = (h.anchorY / effPageH).coerceIn(0.04f, 0.94f)
                    val box = MatchBox(
                        left = 0.06f,
                        top = (yFrac - 0.028f).coerceAtLeast(0.01f),
                        right = 0.94f,
                        bottom = (yFrac + 0.036f).coerceAtMost(0.99f),
                        pageAspect = 0f,
                    )
                    results += SearchHit(
                        pageIndex = page.pageIndex,
                        pageId = page.id,
                        matchCount = hMatch.count,
                        snippet = hMatch.snippet,
                        source = MatchSource.HEADING,
                        anchorY = h.anchorY,
                        matchBoxes = listOf(box),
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

    private fun extractMatchBoxesForPdfPages(
        pdfFile: File,
        pdfPageIndices: Set<Int>,
        normQuery: String,
        isCancelled: (() -> Boolean)?,
    ): Map<Int, List<MatchBox>> {
        val out = HashMap<Int, List<MatchBox>>(pdfPageIndices.size)
        val mem = MemoryUsageSetting.setupMixed(MAX_PDF_MEMORY_BYTES)
        PDDocument.load(pdfFile, "", mem).use { doc ->
            if (doc.isEncrypted) {
                doc.isAllSecurityToBeRemoved = true
            }
            val totalPages = doc.numberOfPages
            for (pdfIdx in pdfPageIndices) {
                if (isCancelled?.invoke() == true) break
                if (pdfIdx !in 0 until totalPages) continue
                val extracted = extractPageGlyphs(doc, pdfIdx)
                if (extracted.glyphs.isNotEmpty()) {
                    val boxes = computeMatchBoxesFromGlyphs(extracted.glyphs, extracted.pageAspect, normQuery)
                    if (boxes.isNotEmpty()) {
                        out[pdfIdx] = boxes
                    }
                }
            }
        }
        return out
    }

    private fun extractPageGlyphs(doc: PDDocument, pdfPageIndex0: Int): ExtractedPageGlyphs {
        val glyphs = ArrayList<GlyphBox>(256)
        var detectedAspect = 595f / 842f
        val page = doc.getPage(pdfPageIndex0)
        val box = page.cropBox ?: page.mediaBox
        if (box != null && box.width > 0f && box.height > 0f) {
            val rot = ((page.rotation % 360) + 360) % 360
            detectedAspect = if (rot == 90 || rot == 270) box.height / box.width else box.width / box.height
        }

        val stripper = object : PDFTextStripper() {
            init {
                sortByPosition = true
                startPage = pdfPageIndex0 + 1
                endPage = pdfPageIndex0 + 1
            }

            override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                if (!textPositions.isNullOrEmpty()) {
                    for (tp in textPositions) {
                        val u = tp.unicode ?: continue
                        val pw = tp.pageWidth.takeIf { it > 0f } ?: continue
                        val ph = tp.pageHeight.takeIf { it > 0f } ?: continue
                        detectedAspect = pw / ph
                        val h = tp.heightDir.takeIf { it > 0.5f } ?: (tp.fontSizeInPt.takeIf { it > 1f } ?: 10f)
                        val w = tp.widthDirAdj.coerceAtLeast(1f)
                        val dir = tp.dir
                        val l: Float
                        val r: Float
                        val t: Float
                        val b: Float
                        if (dir == 90f || dir == 270f) {
                            val gx = tp.x
                            val gy = tp.y
                            l = ((gx - h * 0.6f) / pw).coerceIn(0f, 1f)
                            r = ((gx + h * 0.6f) / pw).coerceIn(l, 1f)
                            t = ((gy - w * 0.5f) / ph).coerceIn(0f, 1f)
                            b = ((gy + w * 0.5f) / ph).coerceIn(t, 1f)
                        } else {
                            val gx = tp.x
                            val gy = tp.y
                            l = (gx / pw).coerceIn(0f, 1f)
                            r = ((gx + w) / pw).coerceIn(l, 1f)
                            t = ((gy - h * 1.15f) / ph).coerceIn(0f, 1f)
                            b = ((gy + h * 0.25f) / ph).coerceIn(t, 1f)
                        }
                        glyphs += GlyphBox(u, l, t, r, b)
                    }
                }
            }

            override fun writeLineSeparator() {
                glyphs += GlyphBox(" ", -1f, -1f, -1f, -1f)
            }

            override fun writeWordSeparator() {
                glyphs += GlyphBox(" ", -1f, -1f, -1f, -1f)
            }
        }
        runCatching { stripper.writeText(doc, StringWriter()) }
        return ExtractedPageGlyphs(detectedAspect, glyphs)
    }

    /**
     * Pure JVM-testable engine mapping normalized query matches (English, logical Hebrew,
     * visual-reversed Hebrew, and per-word-reversed Hebrew) onto tight per-line [MatchBox]es.
     */
    fun computeMatchBoxesFromGlyphs(
        glyphs: List<GlyphBox>,
        pageAspect: Float,
        rawQuery: String,
    ): List<MatchBox> {
        val normQuery = normalizeForSearch(rawQuery)
        if (normQuery.isEmpty() || glyphs.isEmpty()) return emptyList()

        // Build normalized text stream with parallel character -> glyph index mapping
        val totalChars = glyphs.sumOf { it.text.length } + 16
        val sb = StringBuilder(totalChars)
        val charToGlyph = IntArray(totalChars)
        var outLen = 0
        var prevSpace = true

        fun appendMapped(ch: Char, glyphIdx: Int) {
            if (outLen >= charToGlyph.size) return
            sb.append(ch)
            charToGlyph[outLen] = glyphIdx
            outLen++
        }

        for (gIdx in glyphs.indices) {
            val txt = glyphs[gIdx].text
            for (ch in txt) {
                val code = ch.code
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
                        appendMapped(' ', -1)
                        prevSpace = true
                    }
                } else {
                    appendMapped(ch.lowercaseChar(), gIdx)
                    prevSpace = false
                }
            }
        }
        val normText = sb.toString()
        if (normText.isEmpty()) return emptyList()

        // Build candidate search needles (direct logical + RTL visual-reversed fallbacks)
        val needles = ArrayList<String>(3)
        needles += normQuery
        if (containsRtlChars(normQuery)) {
            val revFull = normQuery.reversed()
            if (revFull != normQuery) needles += revFull
            val perWordRev = normQuery.split(' ').joinToString(" ") { w ->
                if (containsRtlChars(w)) w.reversed() else w
            }
            if (perWordRev != normQuery && perWordRev != revFull) needles += perWordRev
        }

        val resultBoxes = ArrayList<MatchBox>()
        for (needle in needles) {
            var idx = normText.indexOf(needle)
            if (idx < 0) continue
            while (idx >= 0 && resultBoxes.size < MAX_BOXES_PER_PAGE) {
                val matchedGlyphs = ArrayList<GlyphBox>(needle.length)
                for (pos in idx until min(idx + needle.length, outLen)) {
                    val gi = charToGlyph[pos]
                    if (gi in glyphs.indices) {
                        val g = glyphs[gi]
                        if (g.left >= 0f && g.top >= 0f) {
                            matchedGlyphs += g
                        }
                    }
                }
                if (matchedGlyphs.isNotEmpty()) {
                    resultBoxes += mergeGlyphsIntoLineBoxes(matchedGlyphs, pageAspect)
                }
                idx = normText.indexOf(needle, idx + needle.length)
            }
            if (resultBoxes.isNotEmpty()) break
        }
        return resultBoxes.take(MAX_BOXES_PER_PAGE)
    }

    private fun mergeGlyphsIntoLineBoxes(
        matchedGlyphs: List<GlyphBox>,
        pageAspect: Float,
    ): List<MatchBox> {
        val boxes = ArrayList<MatchBox>(2)
        var curL = matchedGlyphs[0].left
        var curT = matchedGlyphs[0].top
        var curR = matchedGlyphs[0].right
        var curB = matchedGlyphs[0].bottom

        for (i in 1 until matchedGlyphs.size) {
            val g = matchedGlyphs[i]
            val lineH = max(curB - curT, g.bottom - g.top).coerceAtLeast(0.01f)
            val sameLine = abs(((curT + curB) * 0.5f) - ((g.top + g.bottom) * 0.5f)) <= lineH * 0.9f
            if (sameLine) {
                curL = min(curL, g.left)
                curT = min(curT, g.top)
                curR = max(curR, g.right)
                curB = max(curB, g.bottom)
            } else {
                boxes += MatchBox(curL, curT, curR, curB, pageAspect)
                curL = g.left
                curT = g.top
                curR = g.right
                curB = g.bottom
            }
        }
        boxes += MatchBox(curL, curT, curR, curB, pageAspect)
        return boxes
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
