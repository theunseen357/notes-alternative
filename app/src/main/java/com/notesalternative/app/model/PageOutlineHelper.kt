package com.notesalternative.app.model

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

/**
 * Pure Kotlin/JVM helper for Notebook Outline, Page Titles, Bookmarks, and zero-dependency
 * PDF `/Outlines` (Table of Contents) extraction.
 */
object PageOutlineHelper {

    enum class OutlineSource {
        USER_TITLE,
        HANDWRITTEN_HEADING,
        PDF_OUTLINE,
    }

    data class PdfOutlineRawItem(
        val title: String,
        val pdfPageIndex: Int,
        val level: Int,
    )

    data class OutlineEntry(
        val pageIndex: Int,
        val pageId: String?,
        val title: String,
        val level: Int,
        val source: OutlineSource,
        val isBookmarked: Boolean = false,
        val headingId: String? = null,
        val anchorY: Float = 0f,
        val previewPath: String? = null,
    )

    fun sanitizePageTitle(raw: String): String {
        return raw.replace("\r", " ")
            .replace("\n", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(100)
    }

    fun buildBookmarkedPages(pages: List<PageRecord>): List<PageRecord> {
        return pages.filter { it.isBookmarked }.sortedBy { it.pageIndex }
    }

    fun buildOutlineEntries(
        pages: List<PageRecord>,
        pdfOutlineRaw: List<PdfOutlineRawItem>,
        headings: List<PageHeadingRecord> = emptyList(),
    ): List<OutlineEntry> {
        val out = mutableListOf<OutlineEntry>()
        val sortedPages = pages.sortedBy { it.pageIndex }
        val pageById = sortedPages.associateBy { it.id }

        // 1. User page titles + Lasso handwritten headings, interleaved in natural reading order (pageIndex, anchorY)
        val userItems = mutableListOf<Pair<Float, OutlineEntry>>()
        for (p in sortedPages) {
            if (p.title.isNotBlank()) {
                userItems += -1f to OutlineEntry(
                    pageIndex = p.pageIndex,
                    pageId = p.id,
                    title = p.title.trim(),
                    level = 0,
                    source = OutlineSource.USER_TITLE,
                    isBookmarked = p.isBookmarked,
                )
            }
        }
        for (h in headings) {
            val page = pageById[h.pageId] ?: continue
            userItems += h.anchorY to OutlineEntry(
                pageIndex = page.pageIndex,
                pageId = page.id,
                title = h.title.trim(),
                level = if (page.hasTitle) 1 else 0,
                source = OutlineSource.HANDWRITTEN_HEADING,
                isBookmarked = page.isBookmarked,
                headingId = h.id,
                anchorY = h.anchorY,
                previewPath = h.previewPath,
            )
        }
        userItems.sortWith(compareBy<Pair<Float, OutlineEntry>> { it.second.pageIndex }.thenBy { it.first })
        userItems.forEach { out += it.second }

        // 2. Embedded PDF Table of Contents mapped onto actual notebook page indices
        if (pdfOutlineRaw.isNotEmpty()) {
            val pdfToPage = HashMap<Int, PageRecord>(sortedPages.size)
            for (p in sortedPages) {
                if (p.pdfPageIndex >= 0 && !pdfToPage.containsKey(p.pdfPageIndex)) {
                    pdfToPage[p.pdfPageIndex] = p
                }
            }
            for (raw in pdfOutlineRaw) {
                val mappedPage = pdfToPage[raw.pdfPageIndex]
                    ?: sortedPages.getOrNull(raw.pdfPageIndex)
                    ?: continue
                out += OutlineEntry(
                    pageIndex = mappedPage.pageIndex,
                    pageId = mappedPage.id,
                    title = raw.title,
                    level = raw.level.coerceIn(0, 6),
                    source = OutlineSource.PDF_OUTLINE,
                    isBookmarked = mappedPage.isBookmarked,
                )
            }
        }

        return out
    }

    fun parsePdfOutline(pdfFile: File?): List<PdfOutlineRawItem> {
        if (pdfFile == null || !pdfFile.exists() || !pdfFile.isFile) return emptyList()
        if (pdfFile.length() <= 0L || pdfFile.length() > MAX_PDF_PARSE_BYTES) return emptyList()
        return runCatching {
            val bytes = RandomAccessFile(pdfFile, "r").use { raf ->
                val len = raf.length().toInt()
                val buf = ByteArray(len)
                raf.readFully(buf)
                buf
            }
            parsePdfOutlineBytes(bytes)
        }.getOrDefault(emptyList())
    }

    /**
     * Lightweight, zero-dependency parser for uncompressed PDF `/Outlines` trees (standard in
     * LaTeX/Beamer, Word, PowerPoint, Chrome, LibreOffice, and Moodle slide decks).
     * Strips binary stream payloads before scanning objects so large image-heavy PDFs parse rapidly.
     */
    fun parsePdfOutlineBytes(pdfBytes: ByteArray): List<PdfOutlineRawItem> {
        if (pdfBytes.size < 32) return emptyList()
        val latin = String(pdfBytes, ISO_8859_1)
        val objects = indexIndirectObjectsWithoutStreams(latin)
        if (objects.isEmpty()) return emptyList()

        // Locate /Root catalog object number (prefer last trailer in incremental PDFs)
        val rootObjNum = findRootCatalogObjNum(latin, objects) ?: return emptyList()
        val rootBody = objects[rootObjNum] ?: return emptyList()

        // Find /Outlines root object
        val outlinesRef = findIndirectRef(rootBody, "/Outlines") ?: return emptyList()
        val outlinesBody = objects[outlinesRef] ?: return emptyList()
        val firstItemRef = findIndirectRef(outlinesBody, "/First") ?: return emptyList()

        // Build /Pages tree mapping (pageObjNum -> 0-based pdfPageIndex)
        val pageObjOrder = mutableListOf<Int>()
        val pagesRootRef = findIndirectRef(rootBody, "/Pages")
        if (pagesRootRef != null) {
            collectPageObjectNumbers(pagesRootRef, objects, pageObjOrder, HashSet(), 0)
        }
        val pageObjToIndex = HashMap<Int, Int>(pageObjOrder.size)
        pageObjOrder.forEachIndexed { idx, objNum ->
            pageObjToIndex[objNum] = idx
        }

        // Optional named destinations (/Names -> /Dests or /Dests dictionary)
        val namedDests = collectNamedDestinations(rootBody, objects)

        val result = mutableListOf<PdfOutlineRawItem>()
        val visited = HashSet<Int>()
        traverseOutlineSiblings(
            startObjNum = firstItemRef,
            level = 0,
            objects = objects,
            pageObjToIndex = pageObjToIndex,
            namedDests = namedDests,
            visited = visited,
            out = result,
        )
        return result
    }

    private fun indexIndirectObjectsWithoutStreams(text: String): Map<Int, String> {
        val map = HashMap<Int, String>()
        val len = text.length
        var i = 0
        while (i < len) {
            // Find line or token starting an indirect object: "<num> <gen> obj"
            val objPos = text.indexOf(" obj", i)
            if (objPos < 0) break
            // Verify character right after " obj" is whitespace or delimiter
            val afterObj = objPos + 4
            if (afterObj < len && !isPdfWhitespaceOrDelim(text[afterObj])) {
                i = afterObj
                continue
            }
            // Walk backwards to parse "<objNum> <gen>"
            val objNum = parsePrecedingObjNum(text, objPos)
            if (objNum == null) {
                i = afterObj
                continue
            }
            val endObjPos = findEndObjSkippingStream(text, afterObj)
            if (endObjPos < 0) break

            // Keep only the non-stream dictionary/array portion (cap huge objects safely)
            val streamPos = findStreamStart(text, afterObj, endObjPos)
            val bodyEnd = if (streamPos in afterObj until endObjPos) streamPos else endObjPos
            if (bodyEnd - afterObj <= MAX_SINGLE_OBJECT_CHARS) {
                map[objNum] = text.substring(afterObj, bodyEnd)
            }
            i = endObjPos + 6
            if (map.size >= MAX_INDEXED_OBJECTS) break
        }
        return map
    }

    private fun parsePrecedingObjNum(text: String, objPos: Int): Int? {
        var p = objPos - 1
        while (p >= 0 && text[p] == ' ') p--
        val genEnd = p + 1
        while (p >= 0 && text[p].isDigit()) p--
        if (genEnd - (p + 1) <= 0) return null
        while (p >= 0 && text[p] == ' ') p--
        val numEnd = p + 1
        while (p >= 0 && text[p].isDigit()) p--
        val numStart = p + 1
        if (numEnd - numStart <= 0) return null
        if (p >= 0 && !isPdfWhitespaceOrDelim(text[p])) return null
        return text.substring(numStart, numEnd).toIntOrNull()
    }

    private fun findStreamStart(text: String, from: Int, limit: Int): Int {
        var pos = text.indexOf("stream", from)
        while (pos in from until limit) {
            val beforeOk = pos == from || isPdfWhitespaceOrDelim(text[pos - 1])
            val afterIdx = pos + 6
            val afterOk = afterIdx < limit && (text[afterIdx] == '\n' || text[afterIdx] == '\r')
            if (beforeOk && afterOk) return pos
            pos = text.indexOf("stream", pos + 6)
        }
        return -1
    }

    private fun findEndObjSkippingStream(text: String, from: Int): Int {
        var searchFrom = from
        val firstEndObj = text.indexOf("endobj", from)
        if (firstEndObj < 0) return -1
        val streamPos = findStreamStart(text, from, firstEndObj)
        if (streamPos in from until firstEndObj) {
            val endStream = text.indexOf("endstream", streamPos + 6)
            if (endStream > streamPos) {
                searchFrom = endStream + 9
            }
        }
        return text.indexOf("endobj", searchFrom)
    }

    private fun findRootCatalogObjNum(text: String, objects: Map<Int, String>): Int? {
        // Scan backward for last `/Root <num> <gen> R` in trailer(s)
        var pos = text.lastIndexOf("/Root")
        while (pos >= 0) {
            val sliceEnd = (pos + 40).coerceAtMost(text.length)
            val ref = parseRefAt(text.substring(pos + 5, sliceEnd))
            if (ref != null && objects.containsKey(ref)) return ref
            pos = text.lastIndexOf("/Root", pos - 1)
        }
        // Fallback: find any object containing `/Type /Catalog`
        for ((num, body) in objects) {
            if (CATALOG_REGEX.containsMatchIn(body)) return num
        }
        return null
    }

    private fun collectPageObjectNumbers(
        nodeObjNum: Int,
        objects: Map<Int, String>,
        out: MutableList<Int>,
        visited: MutableSet<Int>,
        depth: Int,
    ) {
        if (depth > 24 || !visited.add(nodeObjNum) || out.size >= MAX_PDF_PAGES) return
        val body = objects[nodeObjNum] ?: return
        val kidsMatch = KIDS_REGEX.find(body)
        if (kidsMatch != null) {
            val kidsContent = kidsMatch.groupValues[1]
            for (m in REF_REGEX.findAll(kidsContent)) {
                val childNum = m.groupValues[1].toIntOrNull() ?: continue
                collectPageObjectNumbers(childNum, objects, out, visited, depth + 1)
            }
        } else if (PAGE_LEAF_REGEX.containsMatchIn(body)) {
            out += nodeObjNum
        }
    }

    private fun collectNamedDestinations(
        rootBody: String,
        objects: Map<Int, String>,
    ): Map<String, String> {
        val map = HashMap<String, String>()
        val namesRef = findIndirectRef(rootBody, "/Names")
        val namesBody = if (namesRef != null) objects[namesRef] else null
        val destsRef = namesBody?.let { findIndirectRef(it, "/Dests") }
            ?: findIndirectRef(rootBody, "/Dests")
        if (destsRef != null) {
            collectNameTreeDests(destsRef, objects, map, HashSet(), 0)
        }
        return map
    }

    private fun collectNameTreeDests(
        objNum: Int,
        objects: Map<Int, String>,
        out: MutableMap<String, String>,
        visited: MutableSet<Int>,
        depth: Int,
    ) {
        if (depth > 16 || !visited.add(objNum) || out.size >= 1500) return
        val body = objects[objNum] ?: return
        val kidsMatch = KIDS_REGEX.find(body)
        if (kidsMatch != null) {
            for (m in REF_REGEX.findAll(kidsMatch.groupValues[1])) {
                val kid = m.groupValues[1].toIntOrNull() ?: continue
                collectNameTreeDests(kid, objects, out, visited, depth + 1)
            }
        }
        val namesIdx = body.indexOf("/Names")
        if (namesIdx >= 0) {
            val arrStart = body.indexOf('[', namesIdx)
            val arrEnd = if (arrStart >= 0) findMatchingBracket(body, arrStart) else -1
            if (arrStart >= 0 && arrEnd > arrStart) {
                parseNamesArray(body.substring(arrStart + 1, arrEnd), out)
            }
        }
    }

    private fun parseNamesArray(content: String, out: MutableMap<String, String>) {
        var i = 0
        val len = content.length
        while (i < len) {
            while (i < len && content[i].isWhitespace()) i++
            if (i >= len) break
            val keyPair = readPdfStringToken(content, i) ?: break
            val key = keyPair.first
            i = keyPair.second
            while (i < len && content[i].isWhitespace()) i++
            if (i >= len) break
            val valueStart = i
            val valueEnd = when (content[i]) {
                '[' -> (findMatchingBracket(content, i) + 1).coerceAtLeast(i + 1)
                '<' -> if (i + 1 < len && content[i + 1] == '<') {
                    val close = content.indexOf(">>", i + 2)
                    if (close >= 0) close + 2 else len
                } else {
                    val close = content.indexOf('>', i + 1)
                    if (close >= 0) close + 1 else len
                }
                else -> {
                    // Indirect ref "<num> <gen> R"
                    val m = REF_REGEX.find(content, i)
                    if (m != null && m.range.first == i) m.range.last + 1 else i + 1
                }
            }
            out[key] = content.substring(valueStart, valueEnd.coerceAtMost(len))
            i = valueEnd
        }
    }

    private fun traverseOutlineSiblings(
        startObjNum: Int,
        level: Int,
        objects: Map<Int, String>,
        pageObjToIndex: Map<Int, Int>,
        namedDests: Map<String, String>,
        visited: MutableSet<Int>,
        out: MutableList<PdfOutlineRawItem>,
    ) {
        if (level > MAX_OUTLINE_DEPTH || out.size >= MAX_OUTLINE_ITEMS) return
        var cur: Int? = startObjNum
        while (cur != null && out.size < MAX_OUTLINE_ITEMS) {
            if (!visited.add(cur)) break
            val body = objects[cur] ?: break
            val title = extractPdfTitle(body)
            val pageIdx = resolveOutlinePageIndex(body, objects, pageObjToIndex, namedDests)
            if (!title.isNullOrBlank() && pageIdx != null && pageIdx >= 0) {
                out += PdfOutlineRawItem(
                    title = sanitizePageTitle(title),
                    pdfPageIndex = pageIdx,
                    level = level,
                )
            }
            val firstChild = findIndirectRef(body, "/First")
            if (firstChild != null) {
                traverseOutlineSiblings(
                    startObjNum = firstChild,
                    level = level + 1,
                    objects = objects,
                    pageObjToIndex = pageObjToIndex,
                    namedDests = namedDests,
                    visited = visited,
                    out = out,
                )
            }
            cur = findIndirectRef(body, "/Next")
        }
    }

    private fun resolveOutlinePageIndex(
        itemBody: String,
        objects: Map<Int, String>,
        pageObjToIndex: Map<Int, Int>,
        namedDests: Map<String, String>,
    ): Int? {
        // 1. Direct /Dest on outline item
        val destVal = extractKeyValue(itemBody, "/Dest")
        if (destVal != null) {
            resolveDestExpression(destVal, objects, pageObjToIndex, namedDests, 0)?.let { return it }
        }
        // 2. /A (Action dictionary or indirect ref) with /D destination
        val actionRef = findIndirectRef(itemBody, "/A")
        val actionBody = if (actionRef != null) {
            objects[actionRef]
        } else {
            extractInlineDict(itemBody, "/A")
        }
        if (actionBody != null) {
            val dVal = extractKeyValue(actionBody, "/D")
            if (dVal != null) {
                resolveDestExpression(dVal, objects, pageObjToIndex, namedDests, 0)?.let { return it }
            }
        }
        return null
    }

    private fun resolveDestExpression(
        expr: String,
        objects: Map<Int, String>,
        pageObjToIndex: Map<Int, Int>,
        namedDests: Map<String, String>,
        depth: Int,
    ): Int? {
        if (depth > 4) return null
        val trimmed = expr.trim()
        if (trimmed.isEmpty()) return null

        // Array destination: "[12 0 R /XYZ ...]" or "[3 /Fit]"
        if (trimmed.startsWith("[")) {
            val inner = trimmed.substring(1).trimStart()
            val refMatch = REF_REGEX.find(inner)
            if (refMatch != null && refMatch.range.first == 0) {
                val pageObj = refMatch.groupValues[1].toIntOrNull()
                if (pageObj != null) return pageObjToIndex[pageObj]
            }
            val numMatch = LEADING_INT_REGEX.find(inner)
            if (numMatch != null) {
                return numMatch.groupValues[1].toIntOrNull()
            }
            return null
        }

        // Indirect reference to a destination array or dict
        val ref = parseRefAt(trimmed)
        if (ref != null) {
            val target = objects[ref] ?: return null
            val targetTrimmed = target.trim()
            if (targetTrimmed.startsWith("[")) {
                return resolveDestExpression(targetTrimmed, objects, pageObjToIndex, namedDests, depth + 1)
            }
            val nestedD = extractKeyValue(targetTrimmed, "/D")
            if (nestedD != null) {
                return resolveDestExpression(nestedD, objects, pageObjToIndex, namedDests, depth + 1)
            }
            return null
        }

        // Named destination string "(section.1)" or "<...>" or "/Name"
        val destName = when {
            trimmed.startsWith("(") || trimmed.startsWith("<") -> readPdfStringToken(trimmed, 0)?.first
            trimmed.startsWith("/") -> trimmed.substring(1).takeWhile { !isPdfWhitespaceOrDelim(it) }
            else -> null
        }
        if (!destName.isNullOrEmpty()) {
            val resolved = namedDests[destName]
            if (resolved != null) {
                return resolveDestExpression(resolved, objects, pageObjToIndex, namedDests, depth + 1)
            }
        }
        return null
    }

    private fun extractPdfTitle(body: String): String? {
        val idx = findKeyPosition(body, "/Title")
        if (idx < 0) return null
        var i = idx + 6
        while (i < body.length && body[i].isWhitespace()) i++
        if (i >= body.length) return null
        return readPdfStringToken(body, i)?.first
    }

    private fun extractKeyValue(body: String, key: String): String? {
        val idx = findKeyPosition(body, key)
        if (idx < 0) return null
        var i = idx + key.length
        while (i < body.length && body[i].isWhitespace()) i++
        if (i >= body.length) return null
        return when (body[i]) {
            '[' -> {
                val end = findMatchingBracket(body, i)
                if (end > i) body.substring(i, end + 1) else null
            }
            '(' -> {
                val tok = readPdfLiteralSpan(body, i)
                if (tok != null) body.substring(i, tok) else null
            }
            '<' -> {
                if (i + 1 < body.length && body[i + 1] == '<') return null
                val end = body.indexOf('>', i + 1)
                if (end > i) body.substring(i, end + 1) else null
            }
            '/' -> {
                var end = i + 1
                while (end < body.length && !isPdfWhitespaceOrDelim(body[end])) end++
                body.substring(i, end)
            }
            else -> {
                val m = REF_REGEX.find(body, i)
                if (m != null && m.range.first == i) m.value else null
            }
        }
    }

    private fun extractInlineDict(body: String, key: String): String? {
        val idx = findKeyPosition(body, key)
        if (idx < 0) return null
        var i = idx + key.length
        while (i < body.length && body[i].isWhitespace()) i++
        if (i + 1 >= body.length || body[i] != '<' || body[i + 1] != '<') return null
        var depth = 0
        var p = i
        while (p + 1 < body.length) {
            if (body[p] == '<' && body[p + 1] == '<') {
                depth++
                p += 2
            } else if (body[p] == '>' && body[p + 1] == '>') {
                depth--
                p += 2
                if (depth == 0) return body.substring(i, p)
            } else {
                p++
            }
        }
        return null
    }

    private fun findIndirectRef(body: String, key: String): Int? {
        val idx = findKeyPosition(body, key)
        if (idx < 0) return null
        val start = idx + key.length
        val end = (start + 32).coerceAtMost(body.length)
        return parseRefAt(body.substring(start, end))
    }

    private fun findKeyPosition(body: String, key: String): Int {
        var pos = body.indexOf(key)
        while (pos >= 0) {
            val after = pos + key.length
            if (after >= body.length || isPdfWhitespaceOrDelim(body[after])) {
                return pos
            }
            pos = body.indexOf(key, after)
        }
        return -1
    }

    private fun parseRefAt(raw: String): Int? {
        val trimmed = raw.trimStart()
        val m = REF_REGEX.find(trimmed) ?: return null
        return if (m.range.first == 0) m.groupValues[1].toIntOrNull() else null
    }

    private fun findMatchingBracket(s: String, openIdx: Int): Int {
        var depth = 0
        var inParens = 0
        var i = openIdx
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && inParens > 0) {
                i += 2
                continue
            }
            if (c == '(') inParens++
            else if (c == ')' && inParens > 0) inParens--
            else if (inParens == 0) {
                if (c == '[') depth++
                else if (c == ']') {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    private fun readPdfLiteralSpan(s: String, openParenIdx: Int): Int? {
        if (openParenIdx >= s.length || s[openParenIdx] != '(') return null
        var depth = 0
        var i = openParenIdx
        while (i < s.length) {
            val c = s[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == '(') depth++
            else if (c == ')') {
                depth--
                if (depth == 0) return i + 1
            }
            i++
        }
        return null
    }

    private fun readPdfStringToken(s: String, startIdx: Int): Pair<String, Int>? {
        if (startIdx >= s.length) return null
        return when (s[startIdx]) {
            '(' -> {
                val end = readPdfLiteralSpan(s, startIdx) ?: return null
                val rawBytes = decodePdfLiteralBytes(s.substring(startIdx + 1, end - 1))
                decodePdfTextBytes(rawBytes) to end
            }
            '<' -> {
                if (startIdx + 1 < s.length && s[startIdx + 1] == '<') return null
                val close = s.indexOf('>', startIdx + 1)
                if (close < 0) return null
                val hex = s.substring(startIdx + 1, close).filter { !it.isWhitespace() }
                val rawBytes = decodeHexBytes(hex)
                decodePdfTextBytes(rawBytes) to (close + 1)
            }
            else -> null
        }
    }

    private fun decodePdfLiteralBytes(raw: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                val next = raw[i + 1]
                when (next) {
                    'n' -> { out.write('\n'.code); i += 2 }
                    'r' -> { out.write('\r'.code); i += 2 }
                    't' -> { out.write('\t'.code); i += 2 }
                    'b' -> { out.write('\b'.code); i += 2 }
                    'f' -> { out.write(0x0C); i += 2 }
                    '(', ')', '\\' -> { out.write(next.code); i += 2 }
                    '\r' -> {
                        i += if (i + 2 < raw.length && raw[i + 2] == '\n') 3 else 2
                    }
                    '\n' -> { i += 2 }
                    in '0'..'7' -> {
                        var oct = 0
                        var digits = 0
                        var p = i + 1
                        while (p < raw.length && digits < 3 && raw[p] in '0'..'7') {
                            oct = (oct shl 3) + (raw[p] - '0')
                            p++
                            digits++
                        }
                        out.write(oct and 0xFF)
                        i = p
                    }
                    else -> { out.write(next.code); i += 2 }
                }
            } else {
                out.write(c.code and 0xFF)
                i++
            }
        }
        return out.toByteArray()
    }

    private fun decodeHexBytes(hex: String): ByteArray {
        val padded = if (hex.length % 2 == 1) "${hex}0" else hex
        val out = ByteArray(padded.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(padded[i * 2], 16)
            val lo = Character.digit(padded[i * 2 + 1], 16)
            out[i] = if (hi >= 0 && lo >= 0) ((hi shl 4) or lo).toByte() else 0
        }
        return out
    }

    private fun decodePdfTextBytes(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFE && b1 == 0xFF) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            }
            if (b0 == 0xFF && b1 == 0xFE) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            }
        }
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        return String(bytes, ISO_8859_1)
    }

    private fun isPdfWhitespaceOrDelim(c: Char): Boolean {
        return c.isWhitespace() || c in "()<>[]{}/%"
    }

    private val ISO_8859_1: Charset = Charsets.ISO_8859_1
    private val REF_REGEX = Regex("""(\d+)\s+\d+\s+R\b""")
    private val LEADING_INT_REGEX = Regex("""^(\d+)\b""")
    private val CATALOG_REGEX = Regex("""/Type\s*/Catalog\b""")
    private val PAGE_LEAF_REGEX = Regex("""/Type\s*/Page(?![sS])\b""")
    private val KIDS_REGEX = Regex("""/Kids\s*\[(.*?)]""", setOf(RegexOption.DOT_MATCHES_ALL))

    private const val MAX_PDF_PARSE_BYTES = 48L * 1024L * 1024L
    private const val MAX_SINGLE_OBJECT_CHARS = 128 * 1024
    private const val MAX_INDEXED_OBJECTS = 25000
    private const val MAX_PDF_PAGES = 4000
    private const val MAX_OUTLINE_DEPTH = 8
    private const val MAX_OUTLINE_ITEMS = 400
}
