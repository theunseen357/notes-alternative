package com.notesalternative.app.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.shape.Shape
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.data.TouchPointList
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin 1-to-1 importer for native Onyx Boox `.note` archives (single-note exports & multi-note backups).
 *
 * Verified directly against real Onyx Boox Go 10.3 (Firmware 4.x) `.note` archives:
 *  - Multi-note archive: top-level `note_tree` protobuf + `<noteId>/shape/...` + `<noteId>/point/...` + `<noteId>/resource/...`
 *  - Single-note archive: `<noteId>/note/pb/note_info` protobuf + `shape/...` + `point/...` + `resource/...` + `template/json/...`
 *  - Exact page dimensions from `note_info.f12` (`pageInfoMap` / `defaultPageRect`) & `pageModel/pb` (`1860×2480`, not toolbar-cropped `f23`)
 *  - Automatic Boox page template mapping (`grid_5_5` / `Small Grid` -> [PageTemplate.SMALL_GRID], etc.)
 *  - Exact Boox pen-type mapping (`2` Ballpoint, `5` Fountain, `15` Marker/Highlighter, `21` Brush, `22/25/60/61` Charcoal)
 *  - Exact pixel-to-mm stroke widths via `shape.f11.dpi` (`320.0` on Go 10.3) & affine matrix scale
 *  - Exact 3×3 affine transform matrix (`shape.f8`) for Lasso-moved, resized, and rotated strokes & shapes
 *  - Embedded PNG/JPEG images (`shape.f12 == 19`, `shape.f14.relativePath` + `resource/data/...` + `shape.f7` placement rect)
 *  - Universal geometric shapes (`shape.f12 == 40`, `shape.f20.featureCollection`): LineString, DirectionLine (arrows),
 *    Polygon (rectangles, rotated rectangles, pentagons, triangles), MultiLineString (coordinate axes), MultiPoint (Oval/circles)
 *  - Strict deleted-stroke filtering (`shape.f15 != 0`, ignoring `stash/archivedShape/`, no orphan point resurrection)
 *  - Uniform aspect-preserving fit scaling into Notes Alternative's exact ISO A4 canvas (`1754×2480` on Go 10.3)
 */
object BooxNoteImporter {

    private const val COLOR_BLACK: Int = 0xFF000000.toInt()
    private const val BOOX_SHAPE_IMAGE: Long = 19L
    private const val BOOX_SHAPE_UNIVERSAL_GEOMETRY: Long = 40L
    private const val DEFAULT_BOOX_DPI: Float = 320f
    private const val MM_PER_INCH: Float = 25.4f
    private const val GEOMETRY_SUBDIV_PX: Float = 22f

    data class ParsedBooxImage(
        val bytes: ByteArray,
        val fileExtension: String,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val zOrder: Int,
    )

    data class ParsedBooxPage(
        val pageId: String,
        val width: Int,
        val height: Int,
        val shapes: List<Shape>,
        val images: List<ParsedBooxImage> = emptyList(),
        val template: PageTemplate = PageTemplate.BLANK,
    )

    data class ParsedBooxNotebook(
        val noteId: String,
        val title: String,
        val canvasWidth: Int,
        val canvasHeight: Int,
        val pages: List<ParsedBooxPage>,
        val folderName: String? = null,
        val defaultTemplate: PageTemplate = PageTemplate.BLANK,
        val folderPath: List<String> = if (folderName.isNullOrBlank()) emptyList() else listOf(folderName),
    )

    data class BooxNotebookHeader(
        val noteId: String,
        val title: String,
        val folderName: String?,
        val defaultTemplate: PageTemplate,
        val canvasWidth: Int,
        val canvasHeight: Int,
        val totalPages: Int,
        val folderPath: List<String> = if (folderName.isNullOrBlank()) emptyList() else listOf(folderName),
    )

    interface BooxImportSink {
        fun onNotebookStart(header: BooxNotebookHeader)
        fun onPageParsed(pageIndex: Int, totalPages: Int, page: ParsedBooxPage)
        fun onNotebookComplete(header: BooxNotebookHeader)
    }

    data class DeviceBooxFile(
        val file: File,
        val isNoteArchive: Boolean,
        val displayLabel: String,
    )

    /**
     * Scans standard Boox device directories (`/sdcard/note`, `/sdcard/note/backup/local`, `/sdcard/Download`, `/sdcard/Documents`)
     * for Boox `.note` archives and Boox-exported PDFs.
     */
    fun scanDeviceBooxFiles(): List<DeviceBooxFile> {
        val ext = Environment.getExternalStorageDirectory() ?: return emptyList()
        val roots = listOf(
            File(ext, "note/backup/local"),
            File(ext, "note"),
            File(ext, "Download"),
            File(ext, "Documents"),
        )
        val seen = HashSet<String>()
        val results = mutableListOf<DeviceBooxFile>()
        for (dir in roots) {
            if (!dir.exists() || !dir.isDirectory) continue
            collectFilesRecursive(dir, 0, 3, seen, results)
        }
        return results.sortedByDescending { it.file.lastModified() }
    }

    private fun collectFilesRecursive(
        dir: File,
        depth: Int,
        maxDepth: Int,
        seen: MutableSet<String>,
        out: MutableList<DeviceBooxFile>,
    ) {
        if (depth > maxDepth) return
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (f.isDirectory) {
                if (!f.name.startsWith(".")) {
                    collectFilesRecursive(f, depth + 1, maxDepth, seen, out)
                }
            } else if (f.isFile && seen.add(f.absolutePath)) {
                val lower = f.name.lowercase()
                if (lower.endsWith(".note")) {
                    out += DeviceBooxFile(f, true, "${f.name}  (Boox .note)")
                } else if (lower.endsWith(".pdf") && f.absolutePath.contains("/note/", ignoreCase = true)) {
                    out += DeviceBooxFile(f, false, "${f.name}  (Boox PDF)")
                }
            }
        }
    }

    private interface ArchiveSource {
        val entryNames: Set<String>
        fun readEntry(name: String): ByteArray?
    }

    private class MapArchiveSource(private val map: Map<String, ByteArray>) : ArchiveSource {
        override val entryNames: Set<String> get() = map.keys
        override fun readEntry(name: String): ByteArray? = map[name]
    }

    /**
     * Zero-payload-RAM ZIP reader backed by random-access [ZipFile]: keeps ONLY relevant
     * entry headers in memory (~100 KB even for 500-page archives) and decompresses each
     * page's files on demand, allowing GC to reclaim each page immediately after persisting.
     */
    private class ZipFileArchiveSource(private val zipFile: ZipFile) : ArchiveSource {
        private val entriesByName: LinkedHashMap<String, ZipEntry> = LinkedHashMap()

        init {
            val en = zipFile.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                if (!e.isDirectory && isRelevantArchiveEntry(e.name)) {
                    entriesByName[e.name] = e
                }
            }
        }

        override val entryNames: Set<String> get() = entriesByName.keys

        override fun readEntry(name: String): ByteArray? {
            val e = entriesByName[name] ?: return null
            return zipFile.getInputStream(e).use { input ->
                val hint = e.size.toInt().takeIf { it in 1..(64 * 1024 * 1024) } ?: 8192
                val baos = ByteArrayOutputStream(hint)
                val buf = ByteArray(16 * 1024)
                var n = input.read(buf)
                while (n > 0) {
                    baos.write(buf, 0, n)
                    n = input.read(buf)
                }
                baos.toByteArray()
            }
        }
    }

    /**
     * O(1) pre-indexed lookup tables built in a single scan over [ArchiveSource.entryNames],
     * eliminating O(pages * entries) string scanning on 150-500 page Boox notebooks.
     */
    private class IndexedArchive(
        val source: ArchiveSource,
        val isMultiNote: Boolean,
        val rootPrefix: String,
    ) {
        val prefixesWithData = HashSet<String>()
        val pointEntriesByPage = HashMap<String, MutableList<String>>()
        val shapeEntriesByPage = HashMap<String, MutableList<String>>()
        val templateEntryByPage = HashMap<String, String>()
        val pageModelEntriesByPrefix = HashMap<String, MutableList<String>>()
        val resourceByPrefixAndFile = HashMap<String, String>()
        val resourceByFile = HashMap<String, String>()
        val discoveredPageIdsByPrefix = HashMap<String, LinkedHashSet<String>>()

        init {
            for (path in source.entryNames) {
                if (!path.startsWith(rootPrefix)) continue
                val rest = path.removePrefix(rootPrefix)
                val notePrefix: String
                val rel: String
                if (isMultiNote) {
                    val slash = rest.indexOf('/')
                    if (slash <= 0) continue
                    val noteDirId = normalizeSimpleUuid(rest.substring(0, slash))
                    notePrefix = rootPrefix + noteDirId + "/"
                    rel = rest.substring(slash + 1)
                } else {
                    notePrefix = rootPrefix
                    rel = rest
                }
                when {
                    rel.startsWith("point/") -> {
                        prefixesWithData.add(notePrefix)
                        val lower = rel.lowercase()
                        if (lower.endsWith("#points") || lower.endsWith(".points")) {
                            val sub = rel.removePrefix("point/")
                            val seg = sub.substringBefore('/').substringBefore('#').substringBefore('.')
                            val pageKey = normalizeSimpleUuid(seg)
                            if (pageKey.isNotEmpty()) {
                                pointEntriesByPage.getOrPut("$notePrefix|$pageKey") { mutableListOf() }.add(path)
                                discoveredPageIdsByPrefix.getOrPut(notePrefix) { LinkedHashSet() }.add(pageKey)
                            }
                        }
                    }
                    rel.startsWith("shape/") -> {
                        prefixesWithData.add(notePrefix)
                        val lower = rel.lowercase()
                        if (lower.endsWith(".zip")) {
                            val fname = rel.removePrefix("shape/")
                            val pageKey = normalizeSimpleUuid(fname.substringBefore('/').substringBefore('#').substringBefore('.'))
                            if (pageKey.isNotEmpty()) {
                                shapeEntriesByPage.getOrPut("$notePrefix|$pageKey") { mutableListOf() }.add(path)
                                discoveredPageIdsByPrefix.getOrPut(notePrefix) { LinkedHashSet() }.add(pageKey)
                            }
                        }
                    }
                    rel.startsWith("template/json/") -> {
                        val fname = rel.removePrefix("template/json/")
                        val pageKey = normalizeSimpleUuid(fname.substringAfterLast('/').substringBefore('.'))
                        if (pageKey.isNotEmpty()) {
                            templateEntryByPage["$notePrefix|$pageKey"] = path
                        }
                    }
                    rel.startsWith("pageModel/pb/") -> {
                        pageModelEntriesByPrefix.getOrPut(notePrefix) { mutableListOf() }.add(path)
                    }
                    rel.startsWith("resource/") -> {
                        val fname = rel.substringAfterLast('/').lowercase()
                        if (fname.isNotEmpty()) {
                            resourceByPrefixAndFile["$notePrefix|$fname"] = path
                            resourceByFile.putIfAbsent(fname, path)
                        }
                    }
                }
            }
            for (list in shapeEntriesByPage.values) {
                if (list.size > 1) list.sort()
            }
        }
    }

    /**
     * Streams a Boox `.note` file from an Android SAF [Uri] page-by-page into [sink] with constant
     * ~10 MB peak RAM (copies once to a temporary cache file using a 64 KB buffer so random-access
     * [ZipFile] never loads the full archive or all pages' strokes into heap).
     */
    fun streamFromUri(
        context: Context,
        uri: Uri,
        fallbackName: String,
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
        sink: BooxImportSink,
    ) {
        val tmpDir = File(context.cacheDir, "boox_import").apply { mkdirs() }
        // Clean up any stale temporary archives left behind by a previous killed import
        val staleCutoff = System.currentTimeMillis() - 3_600_000L
        tmpDir.listFiles()?.forEach { stale ->
            if (stale.isFile && stale.lastModified() < staleCutoff) {
                runCatching { stale.delete() }
            }
        }
        val tmpFile = File(tmpDir, "import_${System.nanoTime()}.note")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot read selected .note file")
            input.use { src ->
                FileOutputStream(tmpFile).use { dst ->
                    val buf = ByteArray(64 * 1024)
                    var n = src.read(buf)
                    while (n > 0) {
                        dst.write(buf, 0, n)
                        n = src.read(buf)
                    }
                    dst.flush()
                }
            }
            streamFromFile(tmpFile, fallbackName, targetWidthPx, targetHeightPx, sink)
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    /**
     * Streams a Boox `.note` [File] directly via random-access [ZipFile] page-by-page into [sink]
     * with O(1) entry lookup and constant ~10 MB peak RAM regardless of page count.
     */
    fun streamFromFile(
        file: File,
        fallbackTitle: String = file.nameWithoutExtension,
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
        sink: BooxImportSink,
    ) {
        ZipFile(file).use { zf ->
            streamFromSource(ZipFileArchiveSource(zf), fallbackTitle, targetWidthPx, targetHeightPx, sink)
        }
    }

    fun parseFromUri(
        context: Context,
        uri: Uri,
        fallbackName: String,
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
    ): List<ParsedBooxNotebook> {
        val collected = mutableListOf<ParsedBooxNotebook>()
        var currentPages = mutableListOf<ParsedBooxPage>()
        streamFromUri(
            context = context,
            uri = uri,
            fallbackName = fallbackName,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            sink = object : BooxImportSink {
                override fun onNotebookStart(header: BooxNotebookHeader) {
                    currentPages = mutableListOf()
                }
                override fun onPageParsed(pageIndex: Int, totalPages: Int, page: ParsedBooxPage) {
                    currentPages += page
                }
                override fun onNotebookComplete(header: BooxNotebookHeader) {
                    collected += ParsedBooxNotebook(
                        noteId = header.noteId,
                        title = header.title,
                        canvasWidth = header.canvasWidth,
                        canvasHeight = header.canvasHeight,
                        pages = currentPages.toList(),
                        folderName = header.folderName,
                        defaultTemplate = header.defaultTemplate,
                        folderPath = header.folderPath,
                    )
                }
            },
        )
        return collected
    }

    fun parseFromFile(
        file: File,
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
    ): List<ParsedBooxNotebook> {
        val collected = mutableListOf<ParsedBooxNotebook>()
        var currentPages = mutableListOf<ParsedBooxPage>()
        streamFromFile(
            file = file,
            fallbackTitle = file.nameWithoutExtension,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            sink = object : BooxImportSink {
                override fun onNotebookStart(header: BooxNotebookHeader) {
                    currentPages = mutableListOf()
                }
                override fun onPageParsed(pageIndex: Int, totalPages: Int, page: ParsedBooxPage) {
                    currentPages += page
                }
                override fun onNotebookComplete(header: BooxNotebookHeader) {
                    collected += ParsedBooxNotebook(
                        noteId = header.noteId,
                        title = header.title,
                        canvasWidth = header.canvasWidth,
                        canvasHeight = header.canvasHeight,
                        pages = currentPages.toList(),
                        folderName = header.folderName,
                        defaultTemplate = header.defaultTemplate,
                        folderPath = header.folderPath,
                    )
                }
            },
        )
        return collected
    }

    /**
     * Parses a Boox `.note` ZIP byte array into one or more editable [ParsedBooxNotebook] objects.
     * Pure JVM-compatible (no Android Context required) for full unit-test coverage.
     */
    fun parseNoteArchive(
        zipBytes: ByteArray,
        fallbackTitle: String = "Boox Note",
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
    ): List<ParsedBooxNotebook> {
        return parseNoteArchiveStream(
            input = ByteArrayInputStream(zipBytes),
            fallbackTitle = fallbackTitle,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
        )
    }

    fun parseNoteArchiveStream(
        input: InputStream,
        fallbackTitle: String = "Boox Note",
        targetWidthPx: Int = 0,
        targetHeightPx: Int = 0,
    ): List<ParsedBooxNotebook> {
        val entries = readAllZipEntries(input, skipHeavyUnusedEntries = true)
        if (entries.isEmpty()) return emptyList()
        val collected = mutableListOf<ParsedBooxNotebook>()
        var currentPages = mutableListOf<ParsedBooxPage>()
        streamFromSource(
            source = MapArchiveSource(entries),
            fallbackTitle = fallbackTitle,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            sink = object : BooxImportSink {
                override fun onNotebookStart(header: BooxNotebookHeader) {
                    currentPages = mutableListOf()
                }
                override fun onPageParsed(pageIndex: Int, totalPages: Int, page: ParsedBooxPage) {
                    currentPages += page
                }
                override fun onNotebookComplete(header: BooxNotebookHeader) {
                    collected += ParsedBooxNotebook(
                        noteId = header.noteId,
                        title = header.title,
                        canvasWidth = header.canvasWidth,
                        canvasHeight = header.canvasHeight,
                        pages = currentPages.toList(),
                        folderName = header.folderName,
                        defaultTemplate = header.defaultTemplate,
                        folderPath = header.folderPath,
                    )
                }
            },
        )
        return collected
    }

    private fun streamFromSource(
        source: ArchiveSource,
        fallbackTitle: String,
        targetWidthPx: Int,
        targetHeightPx: Int,
        sink: BooxImportSink,
    ) {
        if (source.entryNames.isEmpty()) return

        // Detect multi-note (`note_tree`) vs single-note (`note/pb/note_info`)
        val noteTreeEntry = source.entryNames.firstOrNull { it == "note_tree" || it.endsWith("/note_tree") }
        val noteInfoEntry = source.entryNames.firstOrNull { it == "note/pb/note_info" || it.endsWith("/note/pb/note_info") }

        val isMultiNote: Boolean
        val rootPrefix: String
        val metaList: List<RawNoteMeta>

        when {
            noteTreeEntry != null -> {
                isMultiNote = true
                rootPrefix = noteTreeEntry.removeSuffix("note_tree")
                metaList = parseNoteTreeProtobuf(source.readEntry(noteTreeEntry) ?: return)
            }
            noteInfoEntry != null -> {
                isMultiNote = false
                rootPrefix = noteInfoEntry.removeSuffix("note/pb/note_info")
                metaList = parseNoteTreeProtobuf(source.readEntry(noteInfoEntry) ?: return)
            }
            else -> return
        }

        val index = IndexedArchive(source, isMultiNote, rootPrefix)

        // Both multi-note backups (`note_tree`) and single-note exports (`note/pb/note_info` in Boox 4.0+)
        // include ancestor folder records alongside the notebook(s). Identify and map every folder UUID -> name
        // so folders NEVER get duplicated into bogus copies of the notebook's pages, while preserving folder names!
        val folderNamesById = HashMap<String, String>()
        val folderParentById = HashMap<String, String>()
        val folderIds = HashSet<String>()
        val rootNoteId = if (!isMultiNote) {
            normalizeSimpleUuid(rootPrefix.trimEnd('/').substringAfterLast('/'))
        } else {
            ""
        }
        val hasPrimarySingleNote = !isMultiNote && metaList.any { m ->
            val sid = normalizeSimpleUuid(m.noteId)
            (rootNoteId.isNotEmpty() && sid == rootNoteId) ||
                m.noteType == 1L ||
                parsePageNameList(m.activePagesJson).isNotEmpty()
        }

        for (meta in metaList) {
            val simpleId = normalizeSimpleUuid(meta.noteId)
            if (simpleId.isEmpty()) continue
            val hasActivePages = parsePageNameList(meta.activePagesJson).isNotEmpty()
            val isFolderEntry = if (isMultiNote) {
                val notePrefix = rootPrefix + simpleId + "/"
                val hasDataEntries = notePrefix in index.prefixesWithData
                meta.noteType == 0L || (meta.noteType != 1L && !hasActivePages && !hasDataEntries)
            } else {
                hasPrimarySingleNote &&
                    meta.noteType != 1L &&
                    !hasActivePages &&
                    (rootNoteId.isEmpty() || simpleId != rootNoteId)
            }
            if (isFolderEntry) {
                folderIds += simpleId
                if (meta.name.isNotBlank()) {
                    folderNamesById[simpleId] = meta.name.trim()
                }
                val pId = normalizeSimpleUuid(meta.parentId)
                if (pId.isNotEmpty()) {
                    folderParentById[simpleId] = pId
                }
            }
        }

        fun resolveFolderPath(parentRawId: String): List<String> {
            val chain = ArrayList<String>()
            val visited = HashSet<String>()
            var cur = normalizeSimpleUuid(parentRawId)
            while (cur.isNotEmpty() && visited.add(cur)) {
                val nm = folderNamesById[cur]
                if (!nm.isNullOrBlank()) {
                    chain += nm
                }
                cur = folderParentById[cur].orEmpty()
            }
            chain.reverse()
            return chain
        }

        val candidates = if (!isMultiNote) {
            val nonFolders = metaList.filter { normalizeSimpleUuid(it.noteId) !in folderIds }
            val exactRootMatch = if (rootNoteId.isNotEmpty()) {
                nonFolders.firstOrNull { normalizeSimpleUuid(it.noteId) == rootNoteId }
            } else {
                null
            }
            when {
                exactRootMatch != null -> listOf(exactRootMatch)
                nonFolders.isNotEmpty() -> listOf(nonFolders.first())
                else -> metaList.take(1)
            }
        } else {
            metaList.filter { normalizeSimpleUuid(it.noteId) !in folderIds }
        }

        for (meta in candidates) {
            val simpleNoteId = normalizeSimpleUuid(meta.noteId)
            val notePrefix = if (isMultiNote) {
                rootPrefix + simpleNoteId + "/"
            } else {
                rootPrefix
            }
            val title = meta.name.ifBlank { fallbackTitle }
            val folderPath = resolveFolderPath(meta.parentId)
            val folderName = folderPath.lastOrNull()

            // Extract exact full-page dimensions from note_info.f12 & pageModel/pb (e.g. 1860×2480, avoiding toolbar-cropped f23=2354)
            val pageSizeInfo = parsePageSizeMetadata(meta, index, notePrefix)
            val bgHintsByPage = parseBackgroundHints(meta.backgroundJson)

            // Discover ordered page IDs from activePagesJson, falling back to indexed shape/point paths
            val orderedPageIds = parsePageNameList(meta.activePagesJson).toMutableList()
            if (orderedPageIds.isEmpty()) {
                index.discoveredPageIdsByPrefix[notePrefix]?.let { orderedPageIds += it }
            }

            if (orderedPageIds.isEmpty()) {
                val (srcW, srcH) = pageSizeInfo.defaultSize
                val outW = if (targetWidthPx > 0) targetWidthPx else srcW
                val outH = if (targetHeightPx > 0) targetHeightPx else srcH
                val tpl = resolvePageTemplate(index, notePrefix, "page-1", bgHintsByPage)
                val header = BooxNotebookHeader(
                    noteId = meta.noteId,
                    title = title,
                    folderName = folderName,
                    defaultTemplate = tpl,
                    canvasWidth = outW,
                    canvasHeight = outH,
                    totalPages = 1,
                    folderPath = folderPath,
                )
                sink.onNotebookStart(header)
                sink.onPageParsed(0, 1, ParsedBooxPage("page-1", outW, outH, emptyList(), emptyList(), tpl))
                sink.onNotebookComplete(header)
                continue
            }

            val firstPageId = orderedPageIds.first()
            val (firstSrcW, firstSrcH) = pageSizeInfo.perPageSizes[normalizeSimpleUuid(firstPageId)] ?: pageSizeInfo.defaultSize
            val firstFit = targetWidthPx > 0 && targetHeightPx > 0 && (firstSrcW != targetWidthPx || firstSrcH != targetHeightPx)
            val firstOutW = if (firstFit) targetWidthPx else firstSrcW
            val firstOutH = if (firstFit) targetHeightPx else firstSrcH
            val defaultTpl = resolvePageTemplate(index, notePrefix, firstPageId, bgHintsByPage)

            val header = BooxNotebookHeader(
                noteId = meta.noteId,
                title = title,
                folderName = folderName,
                defaultTemplate = defaultTpl,
                canvasWidth = firstOutW,
                canvasHeight = firstOutH,
                totalPages = orderedPageIds.size,
                folderPath = folderPath,
            )
            sink.onNotebookStart(header)

            // Parse & deliver strictly ONE page at a time so GC frees each page's TouchPoints immediately!
            val totalPages = orderedPageIds.size
            for ((pageIdx, pageId) in orderedPageIds.withIndex()) {
                val simplePageId = normalizeSimpleUuid(pageId)
                val (srcW, srcH) = pageSizeInfo.perPageSizes[simplePageId] ?: pageSizeInfo.defaultSize
                val fitToTarget = targetWidthPx > 0 && targetHeightPx > 0 &&
                    (srcW != targetWidthPx || srcH != targetHeightPx)
                val fitScale = if (fitToTarget) {
                    minOf(targetWidthPx.toFloat() / srcW.toFloat(), targetHeightPx.toFloat() / srcH.toFloat())
                } else {
                    1f
                }
                val fitOffsetX = if (fitToTarget) (targetWidthPx.toFloat() - srcW.toFloat() * fitScale) * 0.5f else 0f
                val fitOffsetY = if (fitToTarget) (targetHeightPx.toFloat() - srcH.toFloat() * fitScale) * 0.5f else 0f
                val pageW = if (fitToTarget) targetWidthPx else srcW
                val pageH = if (fitToTarget) targetHeightPx else srcH

                val pageContent = parseContentForPage(
                    index = index,
                    notePrefix = notePrefix,
                    pageId = pageId,
                    defaultWidthMm = meta.defaultPenWidth,
                    coordScale = fitScale,
                    coordOffsetX = fitOffsetX,
                    coordOffsetY = fitOffsetY,
                )
                val template = if (pageIdx == 0) defaultTpl else resolvePageTemplate(index, notePrefix, pageId, bgHintsByPage)
                sink.onPageParsed(
                    pageIndex = pageIdx,
                    totalPages = totalPages,
                    page = ParsedBooxPage(
                        pageId = pageId,
                        width = pageW,
                        height = pageH,
                        shapes = pageContent.shapes,
                        images = pageContent.images,
                        template = template,
                    ),
                )
            }
            sink.onNotebookComplete(header)
        }
    }

    private data class PageContent(
        val shapes: List<Shape>,
        val images: List<ParsedBooxImage>,
    )

    private fun parseContentForPage(
        index: IndexedArchive,
        notePrefix: String,
        pageId: String,
        defaultWidthMm: Float,
        coordScale: Float = 1f,
        coordOffsetX: Float = 0f,
        coordOffsetY: Float = 0f,
    ): PageContent {
        val simpleId = normalizeSimpleUuid(pageId)
        val lookupKey = "$notePrefix|$simpleId"

        // 1. Parse all points files belonging to this page (O(1) lookup, decompressed on demand)
        val strokePointsById = HashMap<String, List<TouchPoint>>()
        val pointPaths = index.pointEntriesByPage[lookupKey].orEmpty()
        for (path in pointPaths) {
            val data = index.source.readEntry(path) ?: continue
            val parsedMap = parsePointsFile(data)
            strokePointsById.putAll(parsedMap)
        }

        // 2. Parse active shape metadata zips belonging to this page (O(1) lookup, pre-sorted)
        val metaShapes = LinkedHashMap<String, RawShapeMeta>()
        val shapePaths = index.shapeEntriesByPage[lookupKey].orEmpty()

        for (shapeZipPath in shapePaths) {
            val zipData = index.source.readEntry(shapeZipPath) ?: continue
            val inner = readAllZipEntries(ByteArrayInputStream(zipData))
            for ((_, pbBytes) in inner) {
                for (rawShape in parseShapeContainerProtobuf(pbBytes)) {
                    val key = normalizeSimpleUuid(rawShape.strokeUuid)
                    if (key.isEmpty()) continue
                    if (rawShape.status != 0L) {
                        // Deleted / removed shape revision — ensure earlier active revision is purged
                        metaShapes.remove(key)
                    } else {
                        metaShapes[key] = rawShape // latest active revision wins
                    }
                }
            }
        }

        // 3. Build Onyx Shapes + Embedded Images preserving exact order, matrices, colors, widths, and geometries
        val outShapes = mutableListOf<Shape>()
        val outImages = mutableListOf<ParsedBooxImage>()

        for ((strokeKey, rawMeta) in metaShapes) {
            if (rawMeta.status != 0L) continue
            when (rawMeta.penType) {
                BOOX_SHAPE_IMAGE -> {
                    val img = buildBooxImage(
                        rawMeta = rawMeta,
                        index = index,
                        notePrefix = notePrefix,
                        fallbackPoints = strokePointsById[strokeKey],
                        zOrder = outImages.size,
                        coordScale = coordScale,
                        coordOffsetX = coordOffsetX,
                        coordOffsetY = coordOffsetY,
                    )
                    if (img != null) {
                        outImages += img
                    }
                }
                BOOX_SHAPE_UNIVERSAL_GEOMETRY -> {
                    val geoShapes = buildUniversalGeometryShapes(
                        rawMeta = rawMeta,
                        fallbackPoints = strokePointsById[strokeKey],
                        defaultWidthMm = defaultWidthMm,
                        coordScale = coordScale,
                        coordOffsetX = coordOffsetX,
                        coordOffsetY = coordOffsetY,
                    )
                    outShapes += geoShapes
                }
                else -> {
                    val pts = strokePointsById.remove(strokeKey) ?: continue
                    if (pts.isEmpty()) continue
                    outShapes += buildOnyxShape(
                        rawMeta = rawMeta,
                        points = pts,
                        defaultWidthMm = defaultWidthMm,
                        coordScale = coordScale,
                        coordOffsetX = coordOffsetX,
                        coordOffsetY = coordOffsetY,
                    )
                }
            }
        }

        // Only fall back to raw points when the page has NO shape/*.zip metadata at all;
        // when shape/*.zip exists, it is authoritative so erased/deleted strokes never reappear!
        if (shapePaths.isEmpty()) {
            for ((_, pts) in strokePointsById) {
                if (pts.isEmpty()) continue
                outShapes += buildOnyxShape(
                    rawMeta = null,
                    points = pts,
                    defaultWidthMm = defaultWidthMm,
                    coordScale = coordScale,
                    coordOffsetX = coordOffsetX,
                    coordOffsetY = coordOffsetY,
                )
            }
        }

        return PageContent(outShapes, outImages)
    }

    private fun buildBooxImage(
        rawMeta: RawShapeMeta,
        index: IndexedArchive,
        notePrefix: String,
        fallbackPoints: List<TouchPoint>?,
        zOrder: Int,
        coordScale: Float,
        coordOffsetX: Float,
        coordOffsetY: Float,
    ): ParsedBooxImage? {
        val resObj = MiniJson.parseObject(rawMeta.resourceJson) ?: return null
        val relPath = (resObj["relativePath"] as? String).orEmpty().trim().trimStart('/')
        val localPath = (resObj["localPath"] as? String).orEmpty().trim()
        val fileName = relPath.substringAfterLast('/').ifBlank { localPath.substringAfterLast('/') }
        if (fileName.isBlank()) return null

        val lowerName = fileName.lowercase()
        val entryPath = index.resourceByPrefixAndFile["$notePrefix|$lowerName"]
            ?: index.resourceByFile[lowerName]
            ?: return null
        val bytes = index.source.readEntry(entryPath) ?: return null
        if (bytes.isEmpty()) return null

        // Placement rect from f7 (already has f8 applied by Boox); fallback to f8 * fallbackPoints
        val rect = parseRectJson(rawMeta.boundingRectJson)
            ?: computeRectFromFallbackPoints(fallbackPoints, parseAffineMatrix(rawMeta.matrixJson))
            ?: return null

        val w = (rect.right - rect.left) * coordScale
        val h = (rect.bottom - rect.top) * coordScale
        if (w < 4f || h < 4f) return null

        val ext = fileName.substringAfterLast('.', "png").lowercase().takeIf {
            it in setOf("png", "jpg", "jpeg", "webp")
        } ?: "png"

        return ParsedBooxImage(
            bytes = bytes,
            fileExtension = ext,
            x = rect.left * coordScale + coordOffsetX,
            y = rect.top * coordScale + coordOffsetY,
            width = w,
            height = h,
            zOrder = zOrder,
        )
    }

    private fun buildUniversalGeometryShapes(
        rawMeta: RawShapeMeta,
        fallbackPoints: List<TouchPoint>?,
        defaultWidthMm: Float,
        coordScale: Float,
        coordOffsetX: Float,
        coordOffsetY: Float,
    ): List<Shape> {
        val matrix = parseAffineMatrix(rawMeta.matrixJson)
        val matrixScale = computeMatrixScale(matrix)
        val dpi = parseExtraDpi(rawMeta.extraJson)
        val baseColor = resolveColorArgb(rawMeta.colorArgb)

        val shapeDataObj = MiniJson.parseObject(rawMeta.shapeDataJson)
        val fcRaw = shapeDataObj?.get("featureCollection") as? String
        val fcObj = if (!fcRaw.isNullOrBlank()) MiniJson.parseObject(fcRaw) else null
        val universalType = (fcObj?.get("universalShapeType") as? String).orEmpty().lowercase()
        val features = (fcObj?.get("features") as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()

        val result = mutableListOf<Shape>()

        for (feat in features) {
            val geom = feat["geometry"] as? Map<*, *> ?: continue
            val geomType = (geom["type"] as? String).orEmpty()
            val coords = geom["coordinates"] as? List<*> ?: continue
            val props = feat["properties"] as? Map<*, *>
            val subType = (props?.get("subType") as? String).orEmpty()
            val strokeAttr = props?.get("strokeAttr") as? Map<*, *>

            val strokeEnabled = (strokeAttr?.get("enableColor") as? Boolean) ?: true
            if (!strokeEnabled) continue

            val featColorNum = (strokeAttr?.get("color") as? Number)?.toLong()
            val featColor = if (featColorNum != null && featColorNum != 0L) {
                resolveColorArgb(featColorNum)
            } else {
                baseColor
            }
            val featWidthRaw = (strokeAttr?.get("width") as? Number)?.toFloat()
                ?.takeIf { it.isFinite() && it > 0f }
                ?: rawMeta.strokeWidth
            val widthMm = resolveStrokeWidthMm(
                rawWidth = featWidthRaw,
                defaultWidthMm = defaultWidthMm,
                dpi = dpi,
                matrixScale = matrixScale,
                coordScale = coordScale,
                isMarker = false,
            )

            fun emitPolyline(worldPts: List<Pair<Float, Float>>) {
                if (worldPts.size < 2) return
                val subdivided = subdividePolyline(worldPts, GEOMETRY_SUBDIV_PX)
                val list = TouchPointList()
                for ((wx, wy) in subdivided) {
                    val fx = wx * coordScale + coordOffsetX
                    val fy = wy * coordScale + coordOffsetY
                    list.add(TouchPoint(fx, fy, 0.5f, 1.0f, 0L))
                }
                result += ShapeFactory.createShape(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                    .setShapeType(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                    .setStrokeColor(featColor)
                    .setStrokeWidth(widthMm)
                    .setTouchPointList(list)
                    .apply { updateShapeRect() }
            }

            when {
                geomType.equals("LineString", ignoreCase = true) -> {
                    val pts = parsePointList(coords).map { applyAffine(matrix, it.first, it.second) }
                    emitPolyline(pts)
                }

                geomType.equals("DirectionLine", ignoreCase = true) -> {
                    val pts = parsePointList(coords).map { applyAffine(matrix, it.first, it.second) }
                    if (pts.size >= 2) {
                        emitPolyline(pts)
                        val pPrev = pts[pts.size - 2]
                        val pEnd = pts.last()
                        val angle = atan2((pEnd.second - pPrev.second).toDouble(), (pEnd.first - pPrev.first).toDouble())
                        val segLen = hypot(pEnd.first - pPrev.first, pEnd.second - pPrev.second)
                        val headLen = minOf((24f * matrixScale).coerceIn(14f, 44f), segLen * 0.35f)
                        if (headLen >= 6f) {
                            val wing1 = Pair(
                                pEnd.first + (headLen * cos(angle + Math.toRadians(150.0))).toFloat(),
                                pEnd.second + (headLen * sin(angle + Math.toRadians(150.0))).toFloat(),
                            )
                            val wing2 = Pair(
                                pEnd.first + (headLen * cos(angle - Math.toRadians(150.0))).toFloat(),
                                pEnd.second + (headLen * sin(angle - Math.toRadians(150.0))).toFloat(),
                            )
                            emitPolyline(listOf(wing1, pEnd, wing2))
                        }
                    }
                }

                geomType.equals("Polygon", ignoreCase = true) ||
                    geomType.equals("MultiLineString", ignoreCase = true) -> {
                    val segments = parseSegmentLists(coords).map { seg ->
                        seg.map { applyAffine(matrix, it.first, it.second) }
                    }
                    val stitched = stitchConnectedPolylines(segments)
                    for (poly in stitched) {
                        emitPolyline(poly)
                    }
                }

                geomType.equals("MultiPoint", ignoreCase = true) &&
                    (subType.equals("Oval", ignoreCase = true) || universalType == "oval" || universalType == "circle") -> {
                    val pts = parsePointList(coords)
                    if (pts.size >= 2) {
                        val (x0, y0) = pts[0]
                        val (x1, y1) = pts[1]
                        val cx = (x0 + x1) * 0.5f
                        val cy = (y0 + y1) * 0.5f
                        val rx = abs(x1 - x0) * 0.5f
                        val ry = abs(y1 - y0) * 0.5f
                        if (rx > 0.5f && ry > 0.5f) {
                            val steps = 72
                            val ellipsePts = ArrayList<Pair<Float, Float>>(steps + 1)
                            for (i in 0..steps) {
                                val theta = (2.0 * PI * i) / steps
                                val lx = cx + (rx * cos(theta)).toFloat()
                                val ly = cy + (ry * sin(theta)).toFloat()
                                ellipsePts += applyAffine(matrix, lx, ly)
                            }
                            val list = TouchPointList()
                            for ((wx, wy) in ellipsePts) {
                                list.add(TouchPoint(wx * coordScale + coordOffsetX, wy * coordScale + coordOffsetY, 0.5f, 1.0f, 0L))
                            }
                            result += ShapeFactory.createShape(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                                .setShapeType(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
                                .setStrokeColor(featColor)
                                .setStrokeWidth(widthMm)
                                .setTouchPointList(list)
                                .apply { updateShapeRect() }
                        }
                    }
                }
            }
        }

        // Fallback if a custom universal shape had an unrecognized geometry type but valid raw points
        if (result.isEmpty() && !fallbackPoints.isNullOrEmpty()) {
            result += buildOnyxShape(
                rawMeta = rawMeta.copy(penType = 2L),
                points = fallbackPoints,
                defaultWidthMm = defaultWidthMm,
                coordScale = coordScale,
                coordOffsetX = coordOffsetX,
                coordOffsetY = coordOffsetY,
            )
        }
        return result
    }

    private fun buildOnyxShape(
        rawMeta: RawShapeMeta?,
        points: List<TouchPoint>,
        defaultWidthMm: Float,
        coordScale: Float = 1f,
        coordOffsetX: Float = 0f,
        coordOffsetY: Float = 0f,
    ): Shape {
        val booxPenType = rawMeta?.penType ?: 2L
        val shapeType = mapBooxPenType(booxPenType)
        val isMarker = shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE
        val color = resolveColorArgb(rawMeta?.colorArgb ?: 0L)
        val matrix = parseAffineMatrix(rawMeta?.matrixJson)
        val hasMatrix = matrix != null
        val matrixScale = computeMatrixScale(matrix)
        val dpi = parseExtraDpi(rawMeta?.extraJson)
        val widthMm = resolveStrokeWidthMm(
            rawWidth = rawMeta?.strokeWidth ?: 0f,
            defaultWidthMm = defaultWidthMm,
            dpi = dpi,
            matrixScale = matrixScale,
            coordScale = coordScale,
            isMarker = isMarker,
        )

        val needsFit = coordScale != 1f || coordOffsetX != 0f || coordOffsetY != 0f
        val list = TouchPointList()
        for (p in points) {
            if (hasMatrix || needsFit) {
                val (mx, my) = if (matrix != null) applyAffine(matrix, p.x, p.y) else (p.x to p.y)
                // Transform in-place to avoid doubling TouchPoint heap allocations on dense pages
                p.x = mx * coordScale + coordOffsetX
                p.y = my * coordScale + coordOffsetY
            }
            list.add(p)
        }
        return ShapeFactory.createShape(shapeType)
            .setShapeType(shapeType)
            .setStrokeColor(color)
            .setStrokeWidth(widthMm)
            .setTouchPointList(list)
            .apply { updateShapeRect() }
    }

    /**
     * Exact Boox Go 10.3 pen-type mapping verified against real `note_info.f11` (`quickPenList`):
     *  - `0, 1, 2` -> Ballpoint / Pencil scribble ([ShapeFactory.SHAPE_PENCIL_SCRIBBLE])
     *  - `5` -> Fountain pen ([ShapeFactory.SHAPE_BRUSH_SCRIBBLE])
     *  - `15` -> Marker / Highlighter ([ShapeFactory.SHAPE_MARKER_SCRIBBLE])
     *  - `6, 20, 21` -> Brush pen ([ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE])
     *  - `22, 25, 60, 61` -> Pencil / Charcoal ([ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE])
     */
    internal fun mapBooxPenType(booxPenType: Long): Int {
        return when (booxPenType.toInt()) {
            5 -> ShapeFactory.SHAPE_BRUSH_SCRIBBLE         // Fountain pen
            15 -> ShapeFactory.SHAPE_MARKER_SCRIBBLE       // Marker / Highlighter
            6, 20, 21 -> ShapeFactory.SHAPE_NEO_BRUSH_SCRIBBLE // Brush pen
            22, 25, 60, 61 -> ShapeFactory.SHAPE_CHARCOAL_SCRIBBLE // Pencil / Charcoal
            else -> ShapeFactory.SHAPE_PENCIL_SCRIBBLE     // Ballpoint (type 2, 0, 1)
        }
    }

    private fun resolveColorArgb(colorArgb: Long): Int {
        val raw = colorArgb.toInt()
        return if (raw == 0) COLOR_BLACK else (raw or (0xFF shl 24))
    }

    private fun resolveStrokeWidthMm(
        rawWidth: Float,
        defaultWidthMm: Float,
        dpi: Float,
        matrixScale: Float,
        coordScale: Float,
        isMarker: Boolean,
    ): Float {
        val baseWidthMm = when {
            rawWidth.isFinite() && rawWidth > 0f -> {
                if (dpi > 50f) {
                    // Real Boox Go 10.3 .note stores f5 in physical pixels alongside f11.dpi (320.0)
                    (rawWidth * matrixScale) * MM_PER_INCH / dpi
                } else if (rawWidth > 1.5f) {
                    // Pixel width without f11 metadata
                    (rawWidth * matrixScale) * MM_PER_INCH / DEFAULT_BOOX_DPI
                } else {
                    // Legacy / synthetic width already specified in mm
                    rawWidth * matrixScale
                }
            }
            defaultWidthMm.isFinite() && defaultWidthMm > 0f -> {
                if (defaultWidthMm > 1.5f) defaultWidthMm * MM_PER_INCH / DEFAULT_BOOX_DPI else defaultWidthMm
            }
            else -> 0.35f
        }
        val scaled = baseWidthMm * coordScale
        return if (isMarker) {
            scaled.coerceIn(0.4f, 25.0f)
        } else {
            scaled.coerceIn(0.15f, 8.0f)
        }
    }

    // ---- Page Size & Template Metadata Helpers ----

    private data class PageSizeMetadata(
        val defaultSize: Pair<Int, Int>,
        val perPageSizes: Map<String, Pair<Int, Int>>,
    )

    private fun parsePageSizeMetadata(
        meta: RawNoteMeta,
        index: IndexedArchive,
        notePrefix: String,
    ): PageSizeMetadata {
        val perPage = HashMap<String, Pair<Int, Int>>()
        var defaultW = 0
        var defaultH = 0

        // 1. Parse note_info.f12 JSON (authoritative pageInfoMap & defaultPageRect)
        val f12 = MiniJson.parseObject(meta.pageInfoJson)
        if (f12 != null) {
            val defRect = f12["defaultPageRect"] as? Map<*, *>
            if (defRect != null) {
                val rw = (((defRect["right"] as? Number)?.toDouble() ?: 0.0) -
                    ((defRect["left"] as? Number)?.toDouble() ?: 0.0)).toInt()
                val rh = (((defRect["bottom"] as? Number)?.toDouble() ?: 0.0) -
                    ((defRect["top"] as? Number)?.toDouble() ?: 0.0)).toInt()
                if (rw > 100 && rh > 100) {
                    defaultW = rw
                    defaultH = rh
                }
            }
            val pageMap = f12["pageInfoMap"] as? Map<*, *>
            if (pageMap != null) {
                for ((k, v) in pageMap) {
                    val key = normalizeSimpleUuid(k?.toString().orEmpty())
                    val info = v as? Map<*, *> ?: continue
                    val pw = (info["width"] as? Number)?.toInt() ?: 0
                    val ph = (info["height"] as? Number)?.toInt() ?: 0
                    if (key.isNotEmpty() && pw > 100 && ph > 100) {
                        perPage[key] = pw to ph
                    }
                }
            }
        }

        // 2. Also read pageModel/pb/* rects only if needed (O(1) indexed lookup)
        if (defaultW <= 100 || defaultH <= 100 || perPage.isEmpty()) {
            val pmPaths = index.pageModelEntriesByPrefix[notePrefix].orEmpty()
            for (path in pmPaths) {
                val data = index.source.readEntry(path) ?: continue
                val pm = parsePageModelProtobuf(data)
                if (pm != null && pm.pageId.isNotEmpty() && pm.width > 100 && pm.height > 100) {
                    val key = normalizeSimpleUuid(pm.pageId)
                    perPage.putIfAbsent(key, pm.width to pm.height)
                    if (defaultW <= 100 || defaultH <= 100) {
                        defaultW = pm.width
                        defaultH = pm.height
                    }
                }
            }
        }

        // 3. Fallback to note_info f22/f23, then Go 10.3 native 1860×2480
        if (defaultW <= 100 || defaultH <= 100) {
            defaultW = meta.canvasWidth.toInt().takeIf { it > 100 } ?: 1860
            defaultH = meta.canvasHeight.toInt().takeIf { it > 100 } ?: 2480
        }
        return PageSizeMetadata(defaultW to defaultH, perPage)
    }

    private fun parseBackgroundHints(bgJson: String): Map<String, String> {
        val out = HashMap<String, String>()
        val root = MiniJson.parseObject(bgJson) ?: return out
        val docBg = root["docBKGround"] as? Map<*, *>
        val docHint = listOfNotNull(
            docBg?.get("title") as? String,
            docBg?.get("resId") as? String,
        ).joinToString(" ")
        if (docHint.isNotBlank()) out["__doc__"] = docHint

        val pageMap = root["pageBKGroundMap"] as? Map<*, *>
        if (pageMap != null) {
            for ((k, v) in pageMap) {
                val key = normalizeSimpleUuid(k?.toString().orEmpty())
                val obj = v as? Map<*, *> ?: continue
                val hint = listOfNotNull(
                    obj["title"] as? String,
                    obj["resId"] as? String,
                ).joinToString(" ")
                if (key.isNotEmpty() && hint.isNotBlank()) {
                    out[key] = hint
                }
            }
        }
        return out
    }

    private fun resolvePageTemplate(
        index: IndexedArchive,
        notePrefix: String,
        pageId: String,
        bgHintsByPage: Map<String, String>,
    ): PageTemplate {
        val simpleId = normalizeSimpleUuid(pageId)
        val hints = StringBuilder()

        // 1. Check template/json/<pageId>.template_json (O(1) indexed lookup)
        val tplPath = index.templateEntryByPage["$notePrefix|$simpleId"]
        val tplEntry = tplPath?.let { index.source.readEntry(it) }
        if (tplEntry != null) {
            val tplObj = MiniJson.parseObject(String(tplEntry, StandardCharsets.UTF_8))
            val props = tplObj?.get("properties") as? Map<*, *>
            val resAttr = props?.get("resourceAttr") as? Map<*, *>
            val imgAttr = props?.get("imageAttr") as? Map<*, *>
            (resAttr?.get("resName") as? String)?.let { hints.append(' ').append(it) }
            (resAttr?.get("assetsResName") as? String)?.let { hints.append(' ').append(it) }
            (imgAttr?.get("relativePath") as? String)?.let { hints.append(' ').append(it) }
        }

        // 2. Append note_info.f13 pageBKGroundMap / docBKGround hints
        bgHintsByPage[simpleId]?.let { hints.append(' ').append(it) }
        if (hints.isBlank()) {
            bgHintsByPage["__doc__"]?.let { hints.append(' ').append(it) }
        }

        return mapTemplateHint(hints.toString())
    }

    internal fun mapTemplateHint(rawHint: String): PageTemplate {
        val h = rawHint.lowercase()
        if (h.isBlank()) return PageTemplate.BLANK
        return when {
            h.contains("cornell") -> PageTemplate.CORNELL
            h.contains("dot") -> PageTemplate.DOTTED
            h.contains("grid_3") || h.contains("3_3") || h.contains("grid_4") || h.contains("4_4") ||
                h.contains("micro grid") || h.contains("tiny grid") -> PageTemplate.SMALL_GRID
            // Boox's standard 5mm square grid ("Small Grid 1" / grid_5_5 = ~59px on Go 10.3)
            // matches Notes Alternative's Medium Grid (~58.5px on A4 1754px width) almost 1-to-1!
            h.contains("grid_5") || h.contains("5_5") || h.contains("small grid") || h.contains("small_grid") ||
                h.contains("grid_6") || h.contains("6_6") || h.contains("grid_7") || h.contains("7_7") ||
                h.contains("medium grid") || h.contains("medium_grid") -> PageTemplate.MEDIUM_GRID
            h.contains("grid") || h.contains("square") || h.contains("math") -> PageTemplate.GRID
            h.contains("wide") && (h.contains("line") || h.contains("rule")) -> PageTemplate.WIDE_LINED
            h.contains("line") || h.contains("rule") || h.contains("college") -> PageTemplate.LINED
            else -> PageTemplate.BLANK
        }
    }

    // ---- Affine Matrix & Geometry Helpers ----

    private data class RectBounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private fun parseRectJson(json: String?): RectBounds? {
        val obj = MiniJson.parseObject(json) ?: return null
        val l = (obj["left"] as? Number)?.toFloat() ?: return null
        val t = (obj["top"] as? Number)?.toFloat() ?: return null
        val r = (obj["right"] as? Number)?.toFloat() ?: return null
        val b = (obj["bottom"] as? Number)?.toFloat() ?: return null
        if (!l.isFinite() || !t.isFinite() || !r.isFinite() || !b.isFinite()) return null
        return RectBounds(minOf(l, r), minOf(t, b), maxOf(l, r), maxOf(t, b))
    }

    private fun computeRectFromFallbackPoints(points: List<TouchPoint>?, matrix: FloatArray?): RectBounds? {
        if (points.isNullOrEmpty()) return null
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in points) {
            val (x, y) = if (matrix != null) applyAffine(matrix, p.x, p.y) else (p.x to p.y)
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }
        return if (minX.isFinite() && maxX > minX && maxY > minY) {
            RectBounds(minX, minY, maxX, maxY)
        } else {
            null
        }
    }

    private fun parseAffineMatrix(matrixJson: String?): FloatArray? {
        if (matrixJson.isNullOrBlank()) return null
        val obj = MiniJson.parseObject(matrixJson) ?: return null
        val vals = (obj["values"] as? List<*>)?.mapNotNull { (it as? Number)?.toFloat() } ?: return null
        if (vals.size < 6) return null
        val arr = FloatArray(9) { idx -> vals.getOrNull(idx) ?: if (idx == 8) 1f else 0f }
        val isIdentity = abs(arr[0] - 1f) < 1e-5f && abs(arr[1]) < 1e-5f && abs(arr[2]) < 1e-5f &&
            abs(arr[3]) < 1e-5f && abs(arr[4] - 1f) < 1e-5f && abs(arr[5]) < 1e-5f
        return if (isIdentity) null else arr
    }

    private fun applyAffine(m: FloatArray?, x: Float, y: Float): Pair<Float, Float> {
        if (m == null) return x to y
        return (m[0] * x + m[1] * y + m[2]) to (m[3] * x + m[4] * y + m[5])
    }

    private fun computeMatrixScale(m: FloatArray?): Float {
        if (m == null) return 1f
        val det = abs(m[0] * m[4] - m[1] * m[3])
        return if (det.isFinite() && det > 1e-6f) sqrt(det) else 1f
    }

    private fun parseExtraDpi(extraJson: String?): Float {
        if (extraJson.isNullOrBlank()) return 0f
        val obj = MiniJson.parseObject(extraJson) ?: return 0f
        val explicit = (obj["dpi"] as? Number)?.toFloat()?.takeIf { it.isFinite() && it > 50f }
        if (explicit != null) return explicit
        // Boox Firmware 4.0 omits `dpi` in f11 while still storing widths in physical 320 DPI pixels
        // alongside `maxPressure` / `displayScale` metadata.
        if (obj.containsKey("maxPressure") || obj.containsKey("displayScale")) {
            return DEFAULT_BOOX_DPI
        }
        return 0f
    }

    private fun parsePointList(list: List<*>): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>(list.size)
        for (item in list) {
            val pair = item as? List<*> ?: continue
            if (pair.size < 2) continue
            val x = (pair[0] as? Number)?.toFloat() ?: continue
            val y = (pair[1] as? Number)?.toFloat() ?: continue
            if (x.isFinite() && y.isFinite()) out += x to y
        }
        return out
    }

    private fun parseSegmentLists(list: List<*>): List<List<Pair<Float, Float>>> {
        val out = mutableListOf<List<Pair<Float, Float>>>()
        for (item in list) {
            val sub = item as? List<*> ?: continue
            val pts = parsePointList(sub)
            if (pts.size >= 2) out += pts
        }
        return out
    }

    private fun stitchConnectedPolylines(segments: List<List<Pair<Float, Float>>>): List<List<Pair<Float, Float>>> {
        if (segments.isEmpty()) return emptyList()
        val out = mutableListOf<MutableList<Pair<Float, Float>>>()
        for (seg in segments) {
            if (seg.size < 2) continue
            val cur = out.lastOrNull()
            if (cur != null) {
                val tail = cur.last()
                val head = seg.first()
                if (hypot(tail.first - head.first, tail.second - head.second) <= 1.5f) {
                    for (i in 1 until seg.size) {
                        cur.add(seg[i])
                    }
                    continue
                }
            }
            out.add(seg.toMutableList())
        }
        return out
    }

    private fun subdividePolyline(pts: List<Pair<Float, Float>>, maxStepPx: Float): List<Pair<Float, Float>> {
        if (pts.size < 2) return pts
        val out = ArrayList<Pair<Float, Float>>(pts.size * 4)
        out.add(pts.first())
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val dist = hypot(b.first - a.first, b.second - a.second)
            val steps = ceil((dist / maxStepPx).toDouble()).toInt().coerceAtLeast(1)
            for (s in 1..steps) {
                val t = s.toFloat() / steps.toFloat()
                out.add(Pair(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t))
            }
        }
        return out
    }

    /**
     * Exact big-endian PointsFile parser matching Onyx Boox `.note` binary specification.
     */
    internal fun parsePointsFile(bytes: ByteArray): Map<String, List<TouchPoint>> {
        val result = LinkedHashMap<String, List<TouchPoint>>()
        if (bytes.size < 80) return result
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)

        // Header: 4 (version) + 36 (pageId) + 36 (pointsId) = 76 bytes
        val tableEnd = bytes.size - 4
        val tableStart = buf.getInt(tableEnd)
        if (tableStart < 76 || tableStart >= tableEnd) return result

        var cursor = tableStart
        val entries = mutableListOf<Triple<String, Int, Int>>()
        while (cursor + 44 <= tableEnd) {
            val uuidBytes = ByteArray(36)
            System.arraycopy(bytes, cursor, uuidBytes, 0, 36)
            val strokeId = normalizeSimpleUuid(String(uuidBytes, StandardCharsets.UTF_8))
            val startAddr = buf.getInt(cursor + 36)
            val packed = buf.getInt(cursor + 40)
            val pointCount = (packed ushr 4) and 0x0FFFFFFF
            cursor += 44
            if (strokeId.isNotEmpty() && startAddr >= 76 && pointCount > 0 && pointCount < 500_000) {
                entries += Triple(strokeId, startAddr, pointCount)
            }
        }

        for ((strokeId, startAddr, pointCount) in entries) {
            if (startAddr.toLong() + pointCount.toLong() * 16L > bytes.size) continue
            val pts = ArrayList<TouchPoint>(pointCount)
            var pOff = startAddr
            for (i in 0 until pointCount) {
                val tsRel = buf.getInt(pOff).toLong() and 0xFFFFFFFFL
                val x = buf.getFloat(pOff + 4)
                val y = buf.getFloat(pOff + 8)
                val tiltX = bytes[pOff + 12].toInt()
                val tiltY = bytes[pOff + 13].toInt()
                val pressureRaw = buf.getShort(pOff + 14).toInt() and 0xFFFF
                pOff += 16

                if (x.isFinite() && y.isFinite()) {
                    val pressure = (pressureRaw.toFloat() / 4095f).coerceIn(0.05f, 1.0f)
                    val tp = TouchPoint(x, y, pressure, 1.0f, tsRel)
                    tp.tiltX = tiltX
                    tp.tiltY = tiltY
                    pts.add(tp)
                }
            }
            if (pts.isNotEmpty()) {
                result[strokeId] = pts
            }
        }
        return result
    }

    // ---- Lightweight Protobuf Wire-Format Reader (zero external dependencies) ----

    private data class RawNoteMeta(
        var noteId: String = "",
        var parentId: String = "",
        var name: String = "",
        var noteType: Long = -1L,
        var defaultPenWidth: Float = 0.5f,
        var pageInfoJson: String = "",
        var backgroundJson: String = "",
        var activePagesJson: String = "",
        var canvasWidth: Float = 1860f,
        var canvasHeight: Float = 2480f,
    )

    private data class RawShapeMeta(
        var strokeUuid: String = "",
        var colorArgb: Long = 0L,
        var strokeWidth: Float = 0f,
        var boundingRectJson: String = "",
        var matrixJson: String = "",
        var extraJson: String = "",
        var penType: Long = 2L,
        var resourceJson: String = "",
        var status: Long = 0L,
        var pointsUuid: String = "",
        var shapeDataJson: String = "",
    )

    private data class RawPageModel(
        val pageId: String,
        val width: Int,
        val height: Int,
    )

    private fun parsePageModelProtobuf(bytes: ByteArray): RawPageModel? {
        val outer = ProtoReader(bytes)
        while (!outer.eof()) {
            val tag = outer.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            if (fieldNum == 1 && wireType == 2) {
                val inner = ProtoReader(outer.readLengthDelimited())
                var pid = ""
                var rectJson = ""
                while (!inner.eof()) {
                    val t = inner.readVarint()
                    val fn = (t ushr 3).toInt()
                    val wt = (t and 0x7).toInt()
                    when {
                        fn == 1 && wt == 2 -> pid = inner.readString()
                        fn == 7 && wt == 2 -> rectJson = inner.readString()
                        else -> inner.skip(wt)
                    }
                }
                val rect = parseRectJson(rectJson)
                if (pid.isNotEmpty() && rect != null) {
                    return RawPageModel(pid, (rect.right - rect.left).toInt(), (rect.bottom - rect.top).toInt())
                }
            } else {
                outer.skip(wireType)
            }
        }
        return null
    }

    private fun parseNoteTreeProtobuf(bytes: ByteArray): List<RawNoteMeta> {
        val out = mutableListOf<RawNoteMeta>()
        val r = ProtoReader(bytes)
        while (!r.eof()) {
            val tag = r.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            if (fieldNum == 1 && wireType == 2) {
                val sub = r.readLengthDelimited()
                out += parseNoteMetadataProtobuf(sub)
            } else {
                r.skip(wireType)
            }
        }
        return out
    }

    private fun parseNoteMetadataProtobuf(bytes: ByteArray): RawNoteMeta {
        val meta = RawNoteMeta()
        val r = ProtoReader(bytes)
        while (!r.eof()) {
            val tag = r.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> meta.noteId = r.readString()
                fieldNum == 2 && wireType == 2 -> if (meta.parentId.isEmpty()) meta.parentId = r.readString()
                fieldNum == 4 && wireType == 2 -> meta.parentId = r.readString()
                fieldNum == 6 && wireType == 2 -> meta.name = r.readString()
                fieldNum == 8 && wireType == 0 -> meta.noteType = r.readVarint()
                fieldNum == 9 && wireType == 5 -> meta.defaultPenWidth = r.readFloat()
                fieldNum == 12 && wireType == 2 -> meta.pageInfoJson = r.readString()
                fieldNum == 13 && wireType == 2 -> meta.backgroundJson = r.readString()
                fieldNum == 20 && wireType == 2 -> meta.activePagesJson = r.readString()
                fieldNum == 22 && wireType == 5 -> meta.canvasWidth = r.readFloat()
                fieldNum == 23 && wireType == 5 -> meta.canvasHeight = r.readFloat()
                else -> r.skip(wireType)
            }
        }
        return meta
    }

    private fun parseShapeContainerProtobuf(bytes: ByteArray): List<RawShapeMeta> {
        val out = mutableListOf<RawShapeMeta>()
        val r = ProtoReader(bytes)
        while (!r.eof()) {
            val tag = r.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            if (fieldNum == 1 && wireType == 2) {
                out += parseShapeProtobuf(r.readLengthDelimited())
            } else {
                r.skip(wireType)
            }
        }
        return out
    }

    private fun parseShapeProtobuf(bytes: ByteArray): RawShapeMeta {
        val meta = RawShapeMeta()
        val r = ProtoReader(bytes)
        while (!r.eof()) {
            val tag = r.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7).toInt()
            when {
                fieldNum == 1 && wireType == 2 -> meta.strokeUuid = r.readString()
                fieldNum == 4 && wireType == 0 -> meta.colorArgb = r.readVarint()
                fieldNum == 5 && wireType == 5 -> meta.strokeWidth = r.readFloat()
                fieldNum == 7 && wireType == 2 -> meta.boundingRectJson = r.readString()
                fieldNum == 8 && wireType == 2 -> meta.matrixJson = r.readString()
                fieldNum == 11 && wireType == 2 -> meta.extraJson = r.readString()
                fieldNum == 12 && wireType == 0 -> meta.penType = r.readVarint()
                fieldNum == 14 && wireType == 2 -> meta.resourceJson = r.readString()
                fieldNum == 15 && wireType == 0 -> meta.status = r.readVarint()
                fieldNum == 16 && wireType == 2 -> meta.pointsUuid = r.readString()
                fieldNum == 20 && wireType == 2 -> meta.shapeDataJson = r.readString()
                else -> r.skip(wireType)
            }
        }
        return meta
    }

    private class ProtoReader(private val data: ByteArray) {
        private var pos = 0

        fun eof(): Boolean = pos >= data.size

        fun readVarint(): Long {
            var shift = 0
            var result = 0L
            while (pos < data.size && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return result
        }

        fun readFloat(): Float {
            if (pos + 4 > data.size) {
                pos = data.size
                return 0f
            }
            val bits = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return java.lang.Float.intBitsToFloat(bits)
        }

        fun readLengthDelimited(): ByteArray {
            val len = readVarint().toInt().coerceAtLeast(0)
            val safeLen = minOf(len, data.size - pos)
            val out = ByteArray(safeLen)
            System.arraycopy(data, pos, out, 0, safeLen)
            pos += safeLen
            return out
        }

        fun readString(): String = String(readLengthDelimited(), StandardCharsets.UTF_8)

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = minOf(data.size, pos + 8)
                2 -> {
                    val len = readVarint().toInt().coerceAtLeast(0)
                    pos = minOf(data.size, pos + len)
                }
                5 -> pos = minOf(data.size, pos + 4)
                else -> pos = data.size
            }
        }
    }

    // ---- Pure-Kotlin RFC-8259 JSON Parser (works identically on Android & JVM unit tests) ----

    internal object MiniJson {
        fun parseObject(json: String?): Map<String, Any?>? {
            if (json.isNullOrBlank()) return null
            return runCatching { Parser(json).parseRoot() as? Map<String, Any?> }.getOrNull()
        }

        private class Parser(private val s: String) {
            private var i = 0

            fun parseRoot(): Any? {
                skipWs()
                return if (i < s.length) parseValue() else null
            }

            private fun skipWs() {
                while (i < s.length && s[i] <= ' ') i++
            }

            private fun parseValue(): Any? {
                skipWs()
                if (i >= s.length) return null
                return when (val c = s[i]) {
                    '{' -> parseObj()
                    '[' -> parseArr()
                    '"' -> parseStr()
                    't' -> if (s.startsWith("true", i)) { i += 4; true } else null
                    'f' -> if (s.startsWith("false", i)) { i += 5; false } else null
                    'n' -> if (s.startsWith("null", i)) { i += 4; null } else null
                    '-', in '0'..'9' -> parseNum()
                    else -> { i++; null }
                }
            }

            private fun parseObj(): Map<String, Any?> {
                val map = LinkedHashMap<String, Any?>()
                i++ // '{'
                skipWs()
                if (i < s.length && s[i] == '}') { i++; return map }
                while (i < s.length) {
                    skipWs()
                    if (i >= s.length || s[i] == '}') { if (i < s.length) i++; break }
                    val key = if (s[i] == '"') {
                        parseStr()
                    } else {
                        // Boox occasionally emits unquoted numeric map keys like {0:5.9}
                        val start = i
                        while (i < s.length && s[i] != ':' && s[i] != '}' && s[i] > ' ') i++
                        s.substring(start, i)
                    }
                    skipWs()
                    if (i < s.length && s[i] == ':') i++
                    val value = parseValue()
                    map[key] = value
                    skipWs()
                    if (i < s.length && s[i] == ',') {
                        i++
                    } else if (i < s.length && s[i] == '}') {
                        i++
                        break
                    } else {
                        break
                    }
                }
                return map
            }

            private fun parseArr(): List<Any?> {
                val list = ArrayList<Any?>()
                i++ // '['
                skipWs()
                if (i < s.length && s[i] == ']') { i++; return list }
                while (i < s.length) {
                    skipWs()
                    if (i >= s.length || s[i] == ']') { if (i < s.length) i++; break }
                    list.add(parseValue())
                    skipWs()
                    if (i < s.length && s[i] == ',') {
                        i++
                    } else if (i < s.length && s[i] == ']') {
                        i++
                        break
                    } else {
                        break
                    }
                }
                return list
            }

            private fun parseStr(): String {
                i++ // '"'
                val sb = StringBuilder()
                while (i < s.length) {
                    val c = s[i++]
                    when (c) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (i >= s.length) break
                            when (val e = s[i++]) {
                                '"', '\\', '/' -> sb.append(e)
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (i + 4 <= s.length) {
                                        val code = s.substring(i, i + 4).toIntOrNull(16)
                                        if (code != null) sb.append(code.toChar())
                                        i += 4
                                    }
                                }
                                else -> sb.append(e)
                            }
                        }
                        else -> sb.append(c)
                    }
                }
                return sb.toString()
            }

            private fun parseNum(): Number {
                val start = i
                var isFloat = false
                if (i < s.length && s[i] == '-') i++
                while (i < s.length) {
                    val c = s[i]
                    if (c in '0'..'9') {
                        i++
                    } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                        isFloat = true
                        i++
                    } else {
                        break
                    }
                }
                val token = s.substring(start, i)
                return if (!isFloat) {
                    token.toLongOrNull() ?: token.toDoubleOrNull() ?: 0.0
                } else {
                    token.toDoubleOrNull() ?: 0.0
                }
            }
        }
    }

    private fun parsePageNameList(jsonStr: String): List<String> {
        if (jsonStr.isBlank()) return emptyList()
        val obj = MiniJson.parseObject(jsonStr)
        val arr = obj?.get("pageNameList") as? List<*>
        if (arr != null) {
            return arr.mapNotNull { (it as? String)?.trim()?.takeIf { id -> id.isNotEmpty() } }
        }
        return emptyList()
    }

    internal fun isRelevantArchiveEntry(entryName: String): Boolean {
        val lower = entryName.lowercase()
        if (lower.startsWith("stash/") || lower.contains("/stash/")) return false
        if (lower.startsWith("virtual/") || lower.contains("/virtual/")) return false
        if (lower.startsWith("extra/") || lower.contains("/extra/")) return false
        if (lower.contains("/note/templateres/") || lower.contains("/resource/content/")) return false
        if (lower.contains("/resource/pb/") || lower.contains("/thumbnails/")) return false
        return true
    }

    private fun readAllZipEntries(
        input: InputStream,
        skipHeavyUnusedEntries: Boolean = false,
    ): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        val buf = ByteArray(16 * 1024)
        ZipInputStream(input).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (!entry.isDirectory && (!skipHeavyUnusedEntries || isRelevantArchiveEntry(name))) {
                    val baos = ByteArrayOutputStream()
                    var read = zis.read(buf)
                    while (read > 0) {
                        baos.write(buf, 0, read)
                        read = zis.read(buf)
                    }
                    map[name] = baos.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return map
    }

    private fun normalizeSimpleUuid(raw: String): String {
        return raw.trim('\u0000', ' ', '\t', '\r', '\n').replace("-", "").lowercase()
    }
}
