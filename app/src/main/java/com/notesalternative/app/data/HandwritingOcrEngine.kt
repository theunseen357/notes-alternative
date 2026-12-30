package com.notesalternative.app.data

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import com.google.mlkit.vision.digitalink.recognition.RecognitionContext
import com.google.mlkit.vision.digitalink.recognition.WritingArea
import com.notesalternative.app.model.PagePreviewGeometry
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.shape.Shape
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 100% offline on-device handwriting recognition & search engine powered by Google ML Kit
 * Digital Ink Recognition (`he` Hebrew + `en-US` English), backed by a persistent per-page
 * SQLite cache (`page_ocr_index`) invalidated automatically whenever `page.updatedAt` changes.
 *
 * Key recognition accuracy & reliability safeguards:
 *  - Strict vertical line-band separation (never merges stacked lines across whitespace) plus
 *    adaptive horizontal WORD-level segmentation so mixed Hebrew + English words on the same line
 *    (and words adjacent to diagrams/math) are recognized cleanly without cross-language corruption.
 *  - Hybrid phrase backup for multi-word same-line segments so wide-spaced words and multi-word
 *    FST language context are also preserved, while tight word highlight boxes always take priority.
 *  - Canonical ML Kit `WritingArea(0, 0)` auto-scaling (`recognizer.recognize(ink)`), full top-10
 *    beam recall, sanitized monotonic relative timestamps, and cross-language multi-word matching.
 */
object HandwritingOcrEngine {

    const val LANG_HE = "he"
    const val LANG_EN = "en-US"
    val SUPPORTED_LANGUAGES = listOf(LANG_HE, LANG_EN)

    private const val CACHE_FORMAT_VERSION = "v4"
    private const val MAX_CANDIDATES_PER_LINE = 10
    private const val MAX_CHUNKS_PER_PAGE = 140
    private const val MAX_BOXES_PER_PAGE = 14
    private const val MIN_POINT_STEP_SQ = 2.25f // 1.5 px decimation keeps tiny Hebrew & cursive loops crisp
    private const val FIRST_CALL_TIMEOUT_SECONDS = 35L
    private const val CHUNK_TIMEOUT_SECONDS = 15L
    private const val DEFAULT_POINT_STEP_MS = 10L
    private const val DEFAULT_STROKE_GAP_MS = 180L

    private val bgIndexExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HandwritingOcrBgIndex").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val inFlightBgPageIds = ConcurrentHashMap.newKeySet<String>()

    data class RawInkPoint(
        val x: Float,
        val y: Float,
        val t: Long,
    )

    data class RawInkStroke(
        val points: List<RawInkPoint>,
        val shapeType: Int,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val startTimeMs: Long,
    )

    data class StrokeLineChunk(
        val strokes: List<RawInkStroke>,
        val normLeft: Float,
        val normTop: Float,
        val normRight: Float,
        val normBottom: Float,
        val rawLeft: Float,
        val rawTop: Float,
        val rawRight: Float,
        val rawBottom: Float,
        val isPhraseBackup: Boolean = false,
    )

    data class IndexedOcrLine(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val candidates: List<String>,
        val isPhraseBackup: Boolean = false,
    )

    data class LineMatchResult(
        val matchCount: Int,
        val snippet: String,
        val matchBoxes: List<PdfTextSearchEngine.MatchBox>,
    )

    data class HandwritingSearchReport(
        val hits: List<PdfTextSearchEngine.SearchHit>,
        val pagesScanned: Int,
        val totalLinesIndexed: Int,
        val lastError: String? = null,
    )

    data class PageOcrInspection(
        val pageIndex: Int,
        val pageWidthPx: Float,
        val pageHeightPx: Float,
        val rawStrokeCount: Int,
        val textChunkCount: Int,
        val linesByLanguage: Map<String, List<IndexedOcrLine>>,
        val errorsByLanguage: Map<String, String>,
    )

    private data class ChunkRecognitionOutcome(
        val lines: List<IndexedOcrLine>,
        val firstError: String?,
        val fatalInitError: Boolean = false,
    )

    data class ModelStatus(
        val hebrewDownloaded: Boolean,
        val englishDownloaded: Boolean,
    ) {
        val anyDownloaded: Boolean get() = hebrewDownloaded || englishDownloaded
        val bothDownloaded: Boolean get() = hebrewDownloaded && englishDownloaded

        fun installedTags(): List<String> = buildList {
            if (hebrewDownloaded) add(LANG_HE)
            if (englishDownloaded) add(LANG_EN)
        }

        fun shortLabel(): String = when {
            hebrewDownloaded && englishDownloaded -> "HE + EN"
            hebrewDownloaded -> "HE"
            englishDownloaded -> "EN"
            else -> "Not downloaded"
        }
    }

    internal fun cacheKeyForLanguage(languageTag: String): String = "$languageTag:$CACHE_FORMAT_VERSION"

    // ---- Offline ML Kit Model Management ----

    private fun buildModel(languageTag: String): DigitalInkRecognitionModel? {
        val identifier = when (languageTag) {
            LANG_HE -> DigitalInkRecognitionModelIdentifier.HE
            LANG_EN -> DigitalInkRecognitionModelIdentifier.EN_US
            else -> runCatching {
                DigitalInkRecognitionModelIdentifier.fromLanguageTag(languageTag)
            }.getOrNull()
        } ?: return null
        return runCatching {
            DigitalInkRecognitionModel.builder(identifier).build()
        }.getOrNull()
    }

    internal fun buildRecognitionContext(widthPx: Float, heightPx: Float): RecognitionContext {
        val safeW = if (widthPx.isFinite()) widthPx.coerceAtLeast(16f) else 100f
        val safeH = if (heightPx.isFinite()) heightPx.coerceAtLeast(16f) else 40f
        return RecognitionContext.builder()
            .setPreContext("")
            .setWritingArea(WritingArea(safeW, safeH))
            .build()
    }

    fun queryModelStatus(): ModelStatus {
        val mgr = runCatching { RemoteModelManager.getInstance() }.getOrNull()
            ?: return ModelStatus(hebrewDownloaded = false, englishDownloaded = false)
        val he = isModelDownloadedSafe(mgr, LANG_HE)
        val en = isModelDownloadedSafe(mgr, LANG_EN)
        return ModelStatus(hebrewDownloaded = he, englishDownloaded = en)
    }

    private fun isModelDownloadedSafe(mgr: RemoteModelManager, languageTag: String): Boolean {
        val model = buildModel(languageTag) ?: return false
        return runCatching {
            Tasks.await(mgr.isModelDownloaded(model), 8, TimeUnit.SECONDS) == true
        }.getOrDefault(false)
    }

    /**
     * Downloads the requested offline handwriting language models (`he` / `en-US`) once (~20 MB each).
     * Once downloaded, recognition and search run 100% offline with zero network usage.
     */
    fun downloadLanguageModels(
        languageTags: List<String>,
        onStep: ((String) -> Unit)? = null,
    ): Result<ModelStatus> {
        return runCatching {
            val mgr = RemoteModelManager.getInstance()
            val conditions = DownloadConditions.Builder().build()
            for (tag in languageTags) {
                val model = buildModel(tag)
                    ?: throw IllegalStateException("Unsupported handwriting model: $tag")
                val already = isModelDownloadedSafe(mgr, tag)
                if (!already) {
                    val label = if (tag == LANG_HE) "Hebrew" else "English"
                    onStep?.invoke("Downloading $label offline model (~20 MB)...")
                    Tasks.await(mgr.download(model, conditions), 180, TimeUnit.SECONDS)
                }
            }
            queryModelStatus()
        }
    }

    fun deleteLanguageModels(languageTags: List<String>): ModelStatus {
        val mgr = runCatching { RemoteModelManager.getInstance() }.getOrNull()
            ?: return ModelStatus(hebrewDownloaded = false, englishDownloaded = false)
        for (tag in languageTags) {
            val model = buildModel(tag) ?: continue
            runCatching {
                Tasks.await(mgr.deleteDownloadedModel(model), 15, TimeUnit.SECONDS)
            }
        }
        return queryModelStatus()
    }

    /**
     * Quietly pre-indexes a single recently edited page in the background (lowest thread priority,
     * 100% offline, zero UI/E-Ink impact) whenever at least one offline ML Kit model is installed
     * so subsequent handwriting searches return near-instantly.
     */
    fun enqueueBackgroundPageIndex(
        repository: NoteRepository,
        notebookId: String,
        pageId: String,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
    ) {
        if (!inFlightBgPageIds.add(pageId)) return
        bgIndexExecutor.execute {
            try {
                val status = queryModelStatus()
                val installed = status.installedTags()
                if (installed.isEmpty()) return@execute

                val page = repository.listPages(notebookId).firstOrNull { it.id == pageId }
                    ?: return@execute
                val inkLen = repository.listNotebookPageInkLengths(notebookId)[pageId] ?: 0
                if (inkLen <= 8) return@execute

                val langsNeeded = installed.filter { lang ->
                    val cacheKey = cacheKeyForLanguage(lang)
                    val row = repository.loadNotebookOcrCache(notebookId, cacheKey)[pageId]
                    row == null || row.pageUpdatedAt != page.updatedAt
                }
                if (langsNeeded.isEmpty()) return@execute

                val shapes = repository.loadPageShapes(pageId)
                val rawStrokes = extractRawInkStrokes(shapes)
                if (rawStrokes.isEmpty()) return@execute
                val (pageW, pageH) = resolveEffectivePageDimensions(page, editorWidthPx, editorHeightPx)
                val chunks = groupStrokesIntoLineChunks(rawStrokes, pageW, pageH)
                if (chunks.isEmpty()) return@execute

                for (lang in langsNeeded) {
                    val model = buildModel(lang) ?: continue
                    val recognizer = runCatching {
                        DigitalInkRecognition.getClient(
                            DigitalInkRecognizerOptions.builder(model)
                                .setMaxResultCount(MAX_CANDIDATES_PER_LINE)
                                .build(),
                        )
                    }.getOrNull() ?: continue
                    try {
                        val outcome = recognizeChunksWithClient(
                            recognizer = recognizer,
                            chunks = chunks,
                            isRtlLanguage = (lang == LANG_HE),
                            firstCallPending = true,
                            isCancelled = null,
                        )
                        if (outcome.firstError == null) {
                            repository.savePageOcrCache(
                                pageId = pageId,
                                languageTag = cacheKeyForLanguage(lang),
                                pageUpdatedAt = page.updatedAt,
                                linesJson = serializeLinesJson(outcome.lines),
                            )
                        }
                    } finally {
                        runCatching { recognizer.close() }
                    }
                }
            } catch (_: Throwable) {
                // Silent best-effort background warmup — never disturb user writing
            } finally {
                inFlightBgPageIds.remove(pageId)
            }
        }
    }

    // ---- Notebook-Wide Cached Offline Handwriting Search ----

    fun searchNotebookHandwriting(
        repository: NoteRepository,
        notebookId: String,
        pages: List<PageRecord>,
        query: String,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
        onProgress: ((indexedNow: Int, totalToIndex: Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): List<PdfTextSearchEngine.SearchHit> {
        return searchNotebookHandwritingDetailed(
            repository = repository,
            notebookId = notebookId,
            pages = pages,
            query = query,
            editorWidthPx = editorWidthPx,
            editorHeightPx = editorHeightPx,
            onProgress = onProgress,
            isCancelled = isCancelled,
        ).hits
    }

    fun searchNotebookHandwritingDetailed(
        repository: NoteRepository,
        notebookId: String,
        pages: List<PageRecord>,
        query: String,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
        onProgress: ((indexedNow: Int, totalToIndex: Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): HandwritingSearchReport {
        val normQuery = PdfTextSearchEngine.normalizeForSearch(query)
        if (normQuery.isEmpty() || pages.isEmpty()) {
            return HandwritingSearchReport(emptyList(), pagesScanned = 0, totalLinesIndexed = 0)
        }

        val status = queryModelStatus()
        if (!status.anyDownloaded) {
            return HandwritingSearchReport(emptyList(), pagesScanned = 0, totalLinesIndexed = 0)
        }

        val targetLangs = chooseLanguagesForQuery(normQuery, status.installedTags())
        if (targetLangs.isEmpty()) {
            return HandwritingSearchReport(emptyList(), pagesScanned = 0, totalLinesIndexed = 0)
        }

        val inkLengths = repository.listNotebookPageInkLengths(notebookId)
        val sortedPages = pages.sortedBy { it.pageIndex }

        // Load SQLite caches per versioned language key & determine which pages still need one-time OCR
        val cachesByLang = LinkedHashMap<String, MutableMap<String, List<IndexedOcrLine>>>()
        val unindexedTasks = ArrayList<Pair<PageRecord, String>>()

        for (lang in targetLangs) {
            val cacheKey = cacheKeyForLanguage(lang)
            val cachedRows = repository.loadNotebookOcrCache(notebookId, cacheKey)
            val parsedMap = HashMap<String, List<IndexedOcrLine>>(cachedRows.size)
            for (page in sortedPages) {
                val blobLen = inkLengths[page.id] ?: 0
                if (blobLen <= 8) {
                    parsedMap[page.id] = emptyList()
                    continue
                }
                val row = cachedRows[page.id]
                if (row != null && row.pageUpdatedAt == page.updatedAt) {
                    parsedMap[page.id] = parseLinesJson(row.linesJson)
                } else {
                    unindexedTasks += (page to lang)
                }
            }
            cachesByLang[lang] = parsedMap
        }

        var lastError: String? = null

        // Index only uncached / newly edited handwritten pages once, persisting ONLY error-free results
        if (unindexedTasks.isNotEmpty()) {
            val totalToIndex = unindexedTasks.size
            var done = 0
            val byLang = unindexedTasks.groupBy({ it.second }, { it.first })
            for ((lang, langPages) in byLang) {
                if (isCancelled?.invoke() == true) {
                    return HandwritingSearchReport(emptyList(), pagesScanned = done, totalLinesIndexed = 0)
                }
                val model = buildModel(lang)
                if (model == null) {
                    if (lastError == null) lastError = "Unavailable handwriting model ($lang)"
                    done += langPages.size
                    continue
                }
                val recognizerRes = runCatching {
                    DigitalInkRecognition.getClient(
                        DigitalInkRecognizerOptions.builder(model)
                            .setMaxResultCount(MAX_CANDIDATES_PER_LINE)
                            .build(),
                    )
                }
                val recognizer = recognizerRes.getOrNull()
                if (recognizer == null) {
                    if (lastError == null) {
                        lastError = describeThrowable(recognizerRes.exceptionOrNull(), "Client init failed ($lang)")
                    }
                    done += langPages.size
                    continue
                }

                val isRtlLang = (lang == LANG_HE)
                val cacheKey = cacheKeyForLanguage(lang)
                var isFirstCallForClient = true
                try {
                    val langCache = cachesByLang.getOrPut(lang) { HashMap() }
                    for (page in langPages) {
                        if (isCancelled?.invoke() == true) {
                            return HandwritingSearchReport(emptyList(), pagesScanned = done, totalLinesIndexed = 0)
                        }
                        done++
                        onProgress?.invoke(done, totalToIndex)

                        val outcome = try {
                            val shapes = repository.loadPageShapes(page.id)
                            val rawStrokes = extractRawInkStrokes(shapes)
                            val (pageW, pageH) = resolveEffectivePageDimensions(page, editorWidthPx, editorHeightPx)
                            val chunks = groupStrokesIntoLineChunks(rawStrokes, pageW, pageH)
                            val rec = recognizeChunksWithClient(
                                recognizer = recognizer,
                                chunks = chunks,
                                isRtlLanguage = isRtlLang,
                                firstCallPending = isFirstCallForClient,
                                isCancelled = isCancelled,
                            )
                            if (chunks.isNotEmpty()) {
                                isFirstCallForClient = false
                            }
                            rec
                        } catch (t: Throwable) {
                            ChunkRecognitionOutcome(
                                lines = emptyList(),
                                firstError = describeThrowable(t, "Page OCR failed"),
                            )
                        }

                        if (isCancelled?.invoke() == true) {
                            return HandwritingSearchReport(emptyList(), pagesScanned = done, totalLinesIndexed = 0)
                        }

                        if (outcome.firstError != null && lastError == null) {
                            lastError = outcome.firstError
                        }

                        langCache[page.id] = outcome.lines
                        // Never poison the persistent cache with an empty row when recognition threw an error
                        if (outcome.firstError == null) {
                            repository.savePageOcrCache(
                                pageId = page.id,
                                languageTag = cacheKey,
                                pageUpdatedAt = page.updatedAt,
                                linesJson = serializeLinesJson(outcome.lines),
                            )
                        }

                        if (outcome.fatalInitError) {
                            break
                        }
                    }
                } finally {
                    runCatching { recognizer.close() }
                }
            }
        }

        // Match normalized query across combined page chunks (supporting cross-language multi-word queries!)
        val hits = ArrayList<PdfTextSearchEngine.SearchHit>()
        var totalLinesIndexed = 0
        for (page in sortedPages) {
            if (isCancelled?.invoke() == true) {
                return HandwritingSearchReport(emptyList(), pagesScanned = sortedPages.size, totalLinesIndexed = totalLinesIndexed)
            }
            val pageAllLines = ArrayList<IndexedOcrLine>()
            for (lang in targetLangs) {
                val lines = cachesByLang[lang]?.get(page.id).orEmpty()
                totalLinesIndexed += lines.size
                pageAllLines += lines
            }
            if (pageAllLines.isEmpty()) continue

            val matched = matchIndexedLines(pageAllLines, normQuery) ?: continue
            val dedupBoxes = ArrayList<PdfTextSearchEngine.MatchBox>(matched.matchBoxes.size)
            for (b in matched.matchBoxes) {
                if (dedupBoxes.size < MAX_BOXES_PER_PAGE && !hasOverlappingBox(dedupBoxes, b)) {
                    dedupBoxes += b
                }
            }
            if (dedupBoxes.isNotEmpty()) {
                val pageH = page.heightPx.takeIf { it > 0 }?.toFloat() ?: 2480f
                val firstAnchorY = (dedupBoxes.first().top * pageH).coerceAtLeast(0f)
                hits += PdfTextSearchEngine.SearchHit(
                    pageIndex = page.pageIndex,
                    pageId = page.id,
                    matchCount = matched.matchCount.coerceAtLeast(dedupBoxes.size),
                    snippet = matched.snippet,
                    source = PdfTextSearchEngine.MatchSource.HANDWRITING,
                    anchorY = firstAnchorY,
                    matchBoxes = dedupBoxes,
                )
            }
        }
        return HandwritingSearchReport(
            hits = hits,
            pagesScanned = sortedPages.size,
            totalLinesIndexed = totalLinesIndexed,
            lastError = lastError,
        )
    }

    /**
     * Runs a fresh (uncached) offline OCR pass on a single [page] for all requested [languageTags]
     * so the user can inspect or copy the exact words & lines recognized on their current page.
     */
    fun inspectPageHandwritingOcr(
        repository: NoteRepository,
        page: PageRecord,
        languageTags: List<String>,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
    ): PageOcrInspection {
        val shapes = repository.loadPageShapes(page.id)
        val rawStrokes = extractRawInkStrokes(shapes)
        val (pageW, pageH) = resolveEffectivePageDimensions(page, editorWidthPx, editorHeightPx)
        val chunks = groupStrokesIntoLineChunks(rawStrokes, pageW, pageH)

        val linesByLang = LinkedHashMap<String, List<IndexedOcrLine>>()
        val errorsByLang = LinkedHashMap<String, String>()

        for (lang in languageTags) {
            val model = buildModel(lang)
            if (model == null) {
                errorsByLang[lang] = "Model identifier unavailable ($lang)"
                continue
            }
            val recognizerRes = runCatching {
                DigitalInkRecognition.getClient(
                    DigitalInkRecognizerOptions.builder(model)
                        .setMaxResultCount(MAX_CANDIDATES_PER_LINE)
                        .build(),
                )
            }
            val recognizer = recognizerRes.getOrNull()
            if (recognizer == null) {
                errorsByLang[lang] = describeThrowable(recognizerRes.exceptionOrNull(), "Client init failed")
                continue
            }
            try {
                val outcome = recognizeChunksWithClient(
                    recognizer = recognizer,
                    chunks = chunks,
                    isRtlLanguage = (lang == LANG_HE),
                    firstCallPending = true,
                    isCancelled = null,
                )
                linesByLang[lang] = outcome.lines
                if (outcome.firstError != null) {
                    errorsByLang[lang] = outcome.firstError
                } else {
                    repository.savePageOcrCache(
                        pageId = page.id,
                        languageTag = cacheKeyForLanguage(lang),
                        pageUpdatedAt = page.updatedAt,
                        linesJson = serializeLinesJson(outcome.lines),
                    )
                }
            } finally {
                runCatching { recognizer.close() }
            }
        }

        val wordChunkCount = chunks.count { !it.isPhraseBackup }
        return PageOcrInspection(
            pageIndex = page.pageIndex,
            pageWidthPx = pageW,
            pageHeightPx = pageH,
            rawStrokeCount = rawStrokes.size,
            textChunkCount = wordChunkCount,
            linesByLanguage = linesByLang,
            errorsByLanguage = errorsByLang,
        )
    }

    /**
     * Resolves the EXACT same logical page coordinate space used by [NotebookThumbnailCache]
     * (`PagePreviewGeometry.resolveEffectivePageDimensions`) so normalized OCR highlight boxes
     * align pixel-for-pixel with Search Result previews without margin-stroke drift.
     */
    internal fun resolveEffectivePageDimensions(
        page: PageRecord,
        editorWidthPx: Int = 0,
        editorHeightPx: Int = 0,
    ): Pair<Float, Float> {
        val (effW, effH) = PagePreviewGeometry.resolveEffectivePageDimensions(
            pageWidthPx = page.widthPx,
            pageHeightPx = page.heightPx,
            editorOverrideW = editorWidthPx,
            editorOverrideH = editorHeightPx,
        )
        return effW.toFloat() to effH.toFloat()
    }

    private fun extractRawInkStrokes(shapes: List<Shape>): List<RawInkStroke> {
        val out = ArrayList<RawInkStroke>(shapes.size)
        for (s in shapes) {
            if (s.isTransparent) continue
            val pts = s.touchPointList?.points ?: continue
            if (pts.isEmpty()) continue
            val rawPts = ArrayList<RawInkPoint>(pts.size)
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var firstT = Long.MAX_VALUE
            var lastKeptX = Float.NaN
            var lastKeptY = Float.NaN

            for (i in pts.indices) {
                val p = pts[i] ?: continue
                if (!p.x.isFinite() || !p.y.isFinite()) continue
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
                if (p.timestamp in 1L until firstT) firstT = p.timestamp

                val keep = i == 0 || i == pts.lastIndex || lastKeptX.isNaN() || run {
                    val dx = p.x - lastKeptX
                    val dy = p.y - lastKeptY
                    (dx * dx + dy * dy) >= MIN_POINT_STEP_SQ
                }
                if (keep) {
                    rawPts += RawInkPoint(p.x, p.y, p.timestamp)
                    lastKeptX = p.x
                    lastKeptY = p.y
                }
            }
            if (rawPts.isNotEmpty() && minX <= maxX && minY <= maxY) {
                out += RawInkStroke(
                    points = rawPts,
                    shapeType = s.shapeType,
                    left = minX,
                    top = minY,
                    right = maxX,
                    bottom = maxY,
                    startTimeMs = if (firstT == Long.MAX_VALUE) 0L else firstT,
                )
            }
        }
        return out
    }

    private fun recognizeChunksWithClient(
        recognizer: DigitalInkRecognizer,
        chunks: List<StrokeLineChunk>,
        isRtlLanguage: Boolean,
        firstCallPending: Boolean,
        isCancelled: (() -> Boolean)?,
    ): ChunkRecognitionOutcome {
        if (chunks.isEmpty()) return ChunkRecognitionOutcome(emptyList(), firstError = null)
        val results = ArrayList<IndexedOcrLine>(chunks.size)
        var firstError: String? = null
        var isFirst = firstCallPending

        for (chunk in chunks) {
            if (isCancelled?.invoke() == true) {
                return ChunkRecognitionOutcome(emptyList(), firstError = firstError)
            }
            val ink = buildMlKitInk(chunk, isRtlLanguage = isRtlLanguage) ?: continue
            val timeoutSec = if (isFirst) FIRST_CALL_TIMEOUT_SECONDS else CHUNK_TIMEOUT_SECONDS
            val recResult = try {
                // Single-arg recognize(ink) uses ML Kit's canonical WritingArea(0, 0) + preContext("")
                // so the native preprocessor auto-scales the ink without tight-box height distortion.
                Tasks.await(recognizer.recognize(ink), timeoutSec, TimeUnit.SECONDS)
            } catch (t: Throwable) {
                val msg = describeThrowable(t, "Recognition failed")
                if (firstError == null) firstError = msg
                val fatal = isFirst && isFatalInitFailure(t)
                if (fatal) {
                    return ChunkRecognitionOutcome(results, firstError = firstError, fatalInitError = true)
                }
                isFirst = false
                continue
            }
            isFirst = false

            val candidates = recResult.candidates
                .mapNotNull { it.text?.trim()?.takeIf { t -> t.isNotEmpty() } }
                .distinct()
                .take(MAX_CANDIDATES_PER_LINE)
            if (candidates.isNotEmpty()) {
                results += IndexedOcrLine(
                    left = chunk.normLeft,
                    top = chunk.normTop,
                    right = chunk.normRight,
                    bottom = chunk.normBottom,
                    candidates = candidates,
                    isPhraseBackup = chunk.isPhraseBackup,
                )
            }
        }
        return ChunkRecognitionOutcome(results, firstError = firstError)
    }

    private fun isFatalInitFailure(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is UnsatisfiedLinkError) return true
            val msg = cur.message.orEmpty()
            if (msg.contains("initialization", ignoreCase = true) ||
                msg.contains("model files", ignoreCase = true) ||
                msg.contains("not downloaded", ignoreCase = true) ||
                msg.contains("not been initialized", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun describeThrowable(t: Throwable?, fallback: String): String {
        if (t == null) return fallback
        val unwrapped = if (t is ExecutionException && t.cause != null) t.cause!! else t
        val root = generateSequence(unwrapped) { it.cause }.last()
        val msg = unwrapped.message?.trim().orEmpty()
        val rootMsg = root.message?.trim().orEmpty()
        return when {
            root !== unwrapped && rootMsg.isNotEmpty() ->
                "${unwrapped.javaClass.simpleName}: $msg (${root.javaClass.simpleName}: $rootMsg)"
            msg.isNotEmpty() -> "${unwrapped.javaClass.simpleName}: $msg"
            else -> unwrapped.javaClass.simpleName
        }.take(180)
    }

    private fun buildMlKitInk(chunk: StrokeLineChunk, isRtlLanguage: Boolean): Ink? {
        val normalizedStrokes = normalizeChunkStrokePoints(chunk, isRtlLanguage = isRtlLanguage)
        if (normalizedStrokes.isEmpty()) return null
        val inkBuilder = Ink.builder()
        for (pts in normalizedStrokes) {
            val sb = Ink.Stroke.builder()
            for (pt in pts) {
                sb.addPoint(Ink.Point.create(pt.x, pt.y, pt.t))
            }
            inkBuilder.addStroke(sb.build())
        }
        return inkBuilder.build()
    }

    /**
     * Pure JVM-testable stroke normalizer for ML Kit Digital Ink:
     *  - Preserves exact chronological writing order when distinct stroke timestamps exist;
     *    falls back to RTL (right-to-left) for Hebrew or LTR (left-to-right) for English when
     *    timestamps are missing (e.g. imported geometric/legacy strokes).
     *  - Translates chunk coordinates cleanly to `(0, 0)`.
     *  - Re-indexes timestamps to smooth, strictly-increasing relative milliseconds starting at `0L`
     *    preserving genuine pen velocity slowdowns (`1..200 ms`) and stroke pauses (`20..1200 ms`)
     *    while preventing Unix-epoch values or multi-minute pauses from corrupting RNN timing.
     */
    internal fun normalizeChunkStrokePoints(
        chunk: StrokeLineChunk,
        isRtlLanguage: Boolean,
    ): List<List<RawInkPoint>> {
        if (chunk.strokes.isEmpty()) return emptyList()

        val hasMeaningfulTimes = chunk.strokes.any { it.startTimeMs > 0L } &&
            chunk.strokes.map { it.startTimeMs }.distinct().size > 1
        val orderedStrokes = when {
            hasMeaningfulTimes -> chunk.strokes.sortedBy { it.startTimeMs }
            isRtlLanguage -> chunk.strokes.sortedByDescending { it.right }
            else -> chunk.strokes.sortedBy { it.left }
        }

        val ox = chunk.rawLeft
        val oy = chunk.rawTop
        val out = ArrayList<List<RawInkPoint>>(orderedStrokes.size)
        var curNormT = 0L
        var prevStrokeEndRawT = Long.MIN_VALUE

        for (stroke in orderedStrokes) {
            if (stroke.points.isEmpty()) continue
            val firstRawT = stroke.points.firstOrNull { it.t > 0L }?.t ?: 0L
            if (out.isNotEmpty()) {
                val rawGap = if (firstRawT > 0L && prevStrokeEndRawT > 0L) {
                    firstRawT - prevStrokeEndRawT
                } else {
                    -1L
                }
                val gapMs = if (rawGap in 20L..1200L) rawGap else DEFAULT_STROKE_GAP_MS
                curNormT += gapMs
            }

            val normPts = ArrayList<RawInkPoint>(stroke.points.size)
            var prevRawT = Long.MIN_VALUE
            for (pt in stroke.points) {
                val lx = pt.x - ox
                val ly = pt.y - oy
                if (!lx.isFinite() || !ly.isFinite()) continue
                if (normPts.isNotEmpty()) {
                    val rawStep = if (pt.t > 0L && prevRawT > 0L) pt.t - prevRawT else -1L
                    val stepMs = when {
                        rawStep in 1L..200L -> rawStep
                        rawStep == 0L -> 4L
                        else -> DEFAULT_POINT_STEP_MS
                    }
                    curNormT += stepMs
                }
                normPts += RawInkPoint(lx, ly, curNormT)
                if (pt.t > 0L) prevRawT = pt.t
            }
            if (normPts.isNotEmpty()) {
                out += normPts
                if (prevRawT > 0L) prevStrokeEndRawT = prevRawT
            }
        }
        return out
    }

    // ---- Pure JVM-Testable Segmentation, Matching & Serialization ----

    /**
     * Chooses which installed language caches (`he`, `en-US`) should be queried for [rawQuery]
     * to maximize speed while catching Hebrew, English, and mixed-script handwriting.
     */
    fun chooseLanguagesForQuery(rawQuery: String, installedTags: List<String>): List<String> {
        if (installedTags.isEmpty()) return emptyList()
        var hasRtl = false
        var hasLatin = false
        for (ch in rawQuery) {
            val c = ch.code
            if (c in 0x0590..0x05FF || c in 0x0600..0x06FF) hasRtl = true
            if (ch in 'A'..'Z' || ch in 'a'..'z') hasLatin = true
        }
        val out = ArrayList<String>(2)
        if (hasRtl && !hasLatin) {
            if (LANG_HE in installedTags) out += LANG_HE
        } else if (hasLatin && !hasRtl) {
            if (LANG_EN in installedTags) out += LANG_EN
            if (LANG_HE in installedTags) out += LANG_HE
        } else {
            if (LANG_HE in installedTags) out += LANG_HE
            if (LANG_EN in installedTags) out += LANG_EN
        }
        return if (out.isNotEmpty()) out else installedTags
    }

    /**
     * Segments full-page strokes into clean WORD-level chunks (plus a phrase-level backup for
     * multi-word same-line segments) suitable for ML Kit Digital Ink:
     *  1. Filters highlighters, horizontal rules, page borders, and giant outlier diagram boxes.
     *  2. Clusters vertical lines strictly by genuine vertical overlap (so stacked lines never
     *     merge across whitespace), then attaches small dots/diacritics/crossbars to nearby bands.
     *  3. Splits each line horizontally into individual words on adaptive word gaps (isolating
     *     mixed Hebrew + English words such as `hebrewWord test` or text next to diagrams).
     *  4. Appends an optional `isPhraseBackup = true` chunk per multi-word line segment (2..6 words)
     *     so wide-spaced single words and multi-word FST context are never lost.
     */
    fun groupStrokesIntoLineChunks(
        strokes: List<RawInkStroke>,
        pageWidthPx: Float,
        pageHeightPx: Float,
    ): List<StrokeLineChunk> {
        if (strokes.isEmpty() || pageWidthPx <= 1f || pageHeightPx <= 1f) return emptyList()

        // 1. Filter out highlighters & giant structural dividers/frames
        val initialFiltered = strokes.filter { s ->
            if (s.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE) return@filter false
            val nw = (s.right - s.left) / pageWidthPx
            val nh = (s.bottom - s.top) / pageHeightPx
            val isWideRule = nw > 0.65f && nh < 0.018f
            val isTallMargin = nh > 0.55f && nw < 0.025f
            val isGiantFrame = nw > 0.50f && nh > 0.30f
            !isWideRule && !isTallMargin && !isGiantFrame
        }
        if (initialFiltered.isEmpty()) return emptyList()

        // 2. Estimate typical character height and filter isolated giant diagram/box outliers
        //    (only when normal text strokes exist so a big single test word is never discarded)
        val rawNormHeights = initialFiltered
            .map { ((it.bottom - it.top) / pageHeightPx).coerceAtLeast(0.004f) }
            .sorted()
        val prelimMedianH = rawNormHeights[rawNormHeights.size / 2].coerceIn(0.012f, 0.20f)
        val nonOutliers = initialFiltered.filter { s ->
            val nw = (s.right - s.left) / pageWidthPx
            val nh = (s.bottom - s.top) / pageHeightPx
            val isGiantDiagram = nh > max(prelimMedianH * 4.5f, 0.25f) ||
                (nw > 0.45f && nh > max(prelimMedianH * 2.5f, 0.14f))
            !isGiantDiagram
        }
        val textStrokes = if (nonOutliers.size >= 2) nonOutliers else initialFiltered

        val normHeights = textStrokes
            .map { ((it.bottom - it.top) / pageHeightPx).coerceAtLeast(0.004f) }
            .sorted()
        val medianH = normHeights[normHeights.size / 2].coerceIn(0.012f, 0.20f)

        // 3. Strict vertical line clustering: process main body strokes first, then small marks
        data class LineBand(
            val strokes: MutableList<RawInkStroke>,
            var top: Float,
            var bottom: Float,
            var left: Float,
            var right: Float,
        )

        val bodyStrokes = ArrayList<RawInkStroke>(textStrokes.size)
        val smallMarks = ArrayList<RawInkStroke>()
        for (s in textStrokes) {
            val sH = (s.bottom - s.top) / pageHeightPx
            val sW = (s.right - s.left) / pageWidthPx
            if (sH < medianH * 0.40f && sW < max(medianH * 1.6f, 0.055f)) {
                smallMarks += s
            } else {
                bodyStrokes += s
            }
        }

        val bands = ArrayList<LineBand>()
        for (s in bodyStrokes.sortedBy { (it.top + it.bottom) * 0.5f }) {
            val sTop = s.top / pageHeightPx
            val sBot = s.bottom / pageHeightPx
            val sLeft = s.left / pageWidthPx
            val sRight = s.right / pageWidthPx
            val sCy = (sTop + sBot) * 0.5f
            val sH = (sBot - sTop).coerceAtLeast(0.004f)

            var bestBand: LineBand? = null
            var bestDist = Float.MAX_VALUE
            for (b in bands) {
                val bH = (b.bottom - b.top).coerceAtLeast(0.004f)
                val bCy = (b.top + b.bottom) * 0.5f
                val overlap = min(b.bottom, sBot) - max(b.top, sTop)
                val minH = min(sH, bH)
                val maxH = max(sH, bH)
                val mergedTop = min(b.top, sTop)
                val mergedBot = max(b.bottom, sBot)
                val allowedSpan = max(medianH * 2.6f, maxH * 1.65f).coerceAtMost(0.32f)
                val dist = abs(sCy - bCy)
                val maxCenterDist = max(medianH * 0.78f, maxH * 0.62f)
                // Require genuine vertical overlap so two stacked lines never merge across whitespace
                val sameBand = (mergedBot - mergedTop) <= allowedSpan &&
                    overlap >= minH * 0.20f &&
                    dist <= maxCenterDist
                if (sameBand && dist < bestDist) {
                    bestDist = dist
                    bestBand = b
                }
            }
            if (bestBand != null) {
                bestBand.strokes += s
                bestBand.top = min(bestBand.top, sTop)
                bestBand.bottom = max(bestBand.bottom, sBot)
                bestBand.left = min(bestBand.left, sLeft)
                bestBand.right = max(bestBand.right, sRight)
            } else {
                bands += LineBand(mutableListOf(s), sTop, sBot, sLeft, sRight)
            }
        }

        // Attach dots, apostrophes, hyphens, and short crossbars to the nearest compatible band
        val markVertMargin = max(medianH * 0.65f, 0.016f)
        val markHorizMargin = max(medianH * 1.8f, 0.045f)
        for (m in smallMarks) {
            val mTop = m.top / pageHeightPx
            val mBot = m.bottom / pageHeightPx
            val mLeft = m.left / pageWidthPx
            val mRight = m.right / pageWidthPx
            val mCy = (mTop + mBot) * 0.5f

            var bestBand: LineBand? = null
            var bestScore = Float.MAX_VALUE
            for (b in bands) {
                val vGap = when {
                    mBot < b.top -> b.top - mBot
                    mTop > b.bottom -> mTop - b.bottom
                    else -> 0f
                }
                if (vGap > markVertMargin) continue
                // Find horizontal proximity to any stroke already in the band
                var minXGap = Float.MAX_VALUE
                for (bs in b.strokes) {
                    val bsL = bs.left / pageWidthPx
                    val bsR = bs.right / pageWidthPx
                    val xGap = when {
                        mRight < bsL -> bsL - mRight
                        mLeft > bsR -> mLeft - bsR
                        else -> 0f
                    }
                    if (xGap < minXGap) minXGap = xGap
                }
                if (minXGap > markHorizMargin) continue
                val score = vGap * 2f + minXGap + abs(mCy - (b.top + b.bottom) * 0.5f) * 0.25f
                if (score < bestScore) {
                    bestScore = score
                    bestBand = b
                }
            }
            if (bestBand != null) {
                bestBand.strokes += m
                bestBand.left = min(bestBand.left, mLeft)
                bestBand.right = max(bestBand.right, mRight)
            } else {
                bands += LineBand(mutableListOf(m), mTop, mBot, mLeft, mRight)
            }
        }

        // 4. Split each vertical band into columns -> individual WORD chunks + phrase-backup chunks
        val chunks = ArrayList<StrokeLineChunk>(bands.size * 3)
        for (band in bands.sortedBy { it.top }) {
            val byX = band.strokes.sortedBy { it.left }
            val lineHeightsPx = byX.map { (it.bottom - it.top).coerceAtLeast(4f) }.sorted()
            val lineCharHPx = lineHeightsPx[lineHeightsPx.size / 2]
                .coerceIn(pageHeightPx * 0.012f, pageHeightPx * 0.18f)

            // Word gap threshold scales with character height on this exact line:
            // keeps letters inside Hebrew/English words unified while cleanly splitting side-by-side words.
            val wordGapPx = max(lineCharHPx * 0.68f, pageWidthPx * 0.022f)
                .coerceAtMost(pageWidthPx * 0.16f)
            val colGapPx = max(lineCharHPx * 3.8f, pageWidthPx * 0.14f)
                .coerceAtMost(pageWidthPx * 0.42f)

            // First split into wide horizontal column segments
            val columnSegments = ArrayList<MutableList<RawInkStroke>>()
            var curCol = mutableListOf(byX[0])
            var curColRight = byX[0].right
            for (i in 1 until byX.size) {
                val s = byX[i]
                if (s.left - curColRight > colGapPx) {
                    columnSegments += curCol
                    curCol = mutableListOf(s)
                    curColRight = s.right
                } else {
                    curCol += s
                    if (s.right > curColRight) curColRight = s.right
                }
            }
            columnSegments += curCol

            for (colStrokes in columnSegments) {
                if (chunks.size >= MAX_CHUNKS_PER_PAGE) break

                // Split this column segment into individual word clusters
                val wordGroups = ArrayList<MutableList<RawInkStroke>>()
                var curWord = mutableListOf(colStrokes[0])
                var curWordRight = colStrokes[0].right
                for (i in 1 until colStrokes.size) {
                    val s = colStrokes[i]
                    val gapPx = s.left - curWordRight
                    if (gapPx > wordGapPx) {
                        wordGroups += curWord
                        curWord = mutableListOf(s)
                        curWordRight = s.right
                    } else {
                        curWord += s
                        if (s.right > curWordRight) curWordRight = s.right
                    }
                }
                wordGroups += curWord

                // Emit every individual word chunk (exact word recognition + pixel-tight highlight boxes)
                for (wg in wordGroups) {
                    if (chunks.size >= MAX_CHUNKS_PER_PAGE) break
                    chunks += buildChunkFromStrokes(wg, pageWidthPx, pageHeightPx, isPhraseBackup = false)
                }

                // When a segment has 2..6 words, also emit a phrase-backup chunk so wide-spaced words
                // or multi-word same-language FST context still get recognized cleanly.
                if (wordGroups.size in 2..6 &&
                    colStrokes.size <= 90 &&
                    chunks.size < MAX_CHUNKS_PER_PAGE
                ) {
                    chunks += buildChunkFromStrokes(colStrokes, pageWidthPx, pageHeightPx, isPhraseBackup = true)
                }
            }
        }
        return chunks
    }

    private fun buildChunkFromStrokes(
        grp: List<RawInkStroke>,
        pageWidthPx: Float,
        pageHeightPx: Float,
        isPhraseBackup: Boolean,
    ): StrokeLineChunk {
        val hasMeaningfulTimes = grp.any { it.startTimeMs > 0L } &&
            grp.map { it.startTimeMs }.distinct().size > 1
        val ordered = if (hasMeaningfulTimes) {
            grp.sortedBy { it.startTimeMs }
        } else {
            grp
        }
        var rL = Float.MAX_VALUE
        var rT = Float.MAX_VALUE
        var rR = -Float.MAX_VALUE
        var rB = -Float.MAX_VALUE
        for (s in ordered) {
            if (s.left < rL) rL = s.left
            if (s.top < rT) rT = s.top
            if (s.right > rR) rR = s.right
            if (s.bottom > rB) rB = s.bottom
        }
        return StrokeLineChunk(
            strokes = ordered,
            normLeft = (rL / pageWidthPx).coerceIn(0f, 1f),
            normTop = (rT / pageHeightPx).coerceIn(0f, 1f),
            normRight = (rR / pageWidthPx).coerceIn(0f, 1f),
            normBottom = (rB / pageHeightPx).coerceIn(0f, 1f),
            rawLeft = rL,
            rawTop = rT,
            rawRight = rR,
            rawBottom = rB,
            isPhraseBackup = isPhraseBackup,
        )
    }

    /**
     * Matches [rawQuery] against a page's [IndexedOcrLine] list:
     *  - Prioritizes tight word-level chunks over wider phrase backups so highlight boxes tightly
     *    wrap the matched word.
     *  - Supports exact substring, Hebrew final/non-final folding, space-collapsed matching,
     *    script-boundary tokenization (splitting glued Hebrew+English tokens), 1-edit fuzzy matching
     *    for words >= 4 chars, 2-edit fuzzy matching for long words >= 7 chars, AND cross-chunk /
     *    cross-language multi-word queries (e.g. searching `"hebrewWord test"`).
     */
    fun matchIndexedLines(lines: List<IndexedOcrLine>, rawQuery: String): LineMatchResult? {
        val normQuery = PdfTextSearchEngine.normalizeForSearch(rawQuery)
        if (normQuery.isEmpty() || lines.isEmpty()) return null

        // Sort tighter word chunks ahead of wider phrase backups so tight word boxes always win
        val orderedLines = lines.sortedWith(
            compareBy<IndexedOcrLine> { it.isPhraseBackup }
                .thenBy { it.right - it.left },
        )

        val direct = matchSingleNeedleAcrossLines(orderedLines, normQuery)
        if (direct != null) return direct

        // Multi-word query fallback: match each word independently across the page's chunks/languages
        // so queries like "hebrewWord test" or multi-word phrases split across chunks still hit!
        val terms = normQuery.split(' ').filter { it.isNotEmpty() }
        if (terms.size >= 2) {
            val combinedBoxes = ArrayList<PdfTextSearchEngine.MatchBox>()
            val snippets = ArrayList<String>(terms.size)
            for (term in terms) {
                val termHit = matchSingleNeedleAcrossLines(orderedLines, term) ?: return null
                if (termHit.snippet.isNotEmpty()) snippets += termHit.snippet
                for (b in termHit.matchBoxes) {
                    if (combinedBoxes.size < MAX_BOXES_PER_PAGE && !hasOverlappingBox(combinedBoxes, b)) {
                        combinedBoxes += b
                    }
                }
            }
            if (combinedBoxes.isNotEmpty()) {
                return LineMatchResult(
                    matchCount = terms.size,
                    snippet = snippets.distinct().joinToString("  •  "),
                    matchBoxes = combinedBoxes,
                )
            }
        }
        return null
    }

    private fun matchSingleNeedleAcrossLines(
        orderedLines: List<IndexedOcrLine>,
        normQuery: String,
    ): LineMatchResult? {
        val queryIsRtl = containsRtl(normQuery)
        val foldedQuery = if (queryIsRtl) foldHebrewFinals(normQuery) else normQuery
        val singleWord = !normQuery.contains(' ')
        val maxFuzzyEdits = when {
            !singleWord -> 0
            normQuery.length >= 7 -> 2
            normQuery.length >= 4 -> 1
            else -> 0
        }

        val boxes = ArrayList<PdfTextSearchEngine.MatchBox>()
        var totalMatches = 0
        var firstSnippet = ""

        for (line in orderedLines) {
            if (boxes.size >= MAX_BOXES_PER_PAGE) break
            // Skip phrase backup if a tight word-level match already sits inside this phrase's bounds
            if (line.isPhraseBackup && hasOverlappingBox(
                    boxes,
                    PdfTextSearchEngine.MatchBox(line.left, line.top, line.right, line.bottom),
                )
            ) {
                continue
            }
            var matchedSpan: Pair<Int, Int>? = null
            var matchedNormCand = ""

            // Pass 1: exact substring across all top-K candidates
            for (cand in line.candidates) {
                val normCand = PdfTextSearchEngine.normalizeForSearch(cand)
                val idx = normCand.indexOf(normQuery)
                if (idx >= 0) {
                    matchedSpan = idx to (idx + normQuery.length)
                    matchedNormCand = normCand
                    break
                }
            }

            // Pass 1.5: Hebrew final-letter tolerant exact match (kaf, mem, nun, pe, tsadi)
            if (matchedSpan == null && queryIsRtl) {
                for (cand in line.candidates) {
                    val normCand = PdfTextSearchEngine.normalizeForSearch(cand)
                    val foldedCand = foldHebrewFinals(normCand)
                    val idx = foldedCand.indexOf(foldedQuery)
                    if (idx >= 0) {
                        matchedSpan = idx to (idx + foldedQuery.length)
                        matchedNormCand = normCand
                        break
                    }
                }
            }

            // Pass 1.75: Space-collapsed match when OCR splits one handwritten word with a space
            if (matchedSpan == null && singleWord && normQuery.length >= 3) {
                for (cand in line.candidates) {
                    val normCand = PdfTextSearchEngine.normalizeForSearch(cand)
                    val span = findSpaceCollapsedSpan(normCand, foldedQuery, foldFinals = queryIsRtl)
                    if (span != null) {
                        matchedSpan = span
                        matchedNormCand = normCand
                        break
                    }
                }
            }

            // Pass 2: Script-aware Damerau-Levenshtein fuzzy token match (1 edit for >=4 chars, 2 edits for >=7 chars)
            if (matchedSpan == null && maxFuzzyEdits > 0) {
                outer@ for (cand in line.candidates) {
                    val normCand = PdfTextSearchEngine.normalizeForSearch(cand)
                    for ((start, end) in extractScriptAwareTokenSpans(normCand)) {
                        val token = normCand.substring(start, end)
                        val cmpToken = if (queryIsRtl) foldHebrewFinals(token) else token
                        if (abs(cmpToken.length - foldedQuery.length) <= maxFuzzyEdits &&
                            isWithinEditDistance(cmpToken, foldedQuery, maxFuzzyEdits)
                        ) {
                            matchedSpan = start to end
                            matchedNormCand = normCand
                            break@outer
                        }
                    }
                }
            }

            // Pass 2.25: Prefix fuzzy token match for partial-word queries (>=4 chars) with up to 1 edit
            if (matchedSpan == null && singleWord && foldedQuery.length >= 4) {
                outer@ for (cand in line.candidates) {
                    val normCand = PdfTextSearchEngine.normalizeForSearch(cand)
                    for ((start, end) in extractScriptAwareTokenSpans(normCand)) {
                        val token = normCand.substring(start, end)
                        val cmpToken = if (queryIsRtl) foldHebrewFinals(token) else token
                        if (cmpToken.length > foldedQuery.length) {
                            val prefix = cmpToken.substring(0, foldedQuery.length)
                            if (isWithinEditDistanceOne(prefix, foldedQuery)) {
                                matchedSpan = start to end
                                matchedNormCand = normCand
                                break@outer
                            }
                        }
                    }
                }
            }

            // Pass 2.5: Controlled Hebrew visually-confusable handwriting match (dalet/resh, he/chet/tav, bet/kaf, vav/yod)
            if (matchedSpan == null && queryIsRtl && singleWord && foldedQuery.length >= 4) {
                val confusableQuery = foldHebrewVisualConfusables(foldedQuery)
                val maxConfusableEdits = max(2, foldedQuery.length / 2)
                outer@ for (cand in line.candidates) {
                    val normCand = PdfTextSearchEngine.normalizeForSearch(cand)
                    for ((start, end) in extractScriptAwareTokenSpans(normCand)) {
                        val token = normCand.substring(start, end)
                        val cmpToken = foldHebrewFinals(token)
                        if (cmpToken.length == foldedQuery.length &&
                            foldHebrewVisualConfusables(cmpToken) == confusableQuery &&
                            isWithinEditDistance(cmpToken, foldedQuery, maxConfusableEdits)
                        ) {
                            matchedSpan = start to end
                            matchedNormCand = normCand
                            break@outer
                        }
                    }
                }
            }

            if (matchedSpan != null && matchedNormCand.isNotEmpty()) {
                val box = projectWordSpanToLineBox(
                    line = line,
                    normLine = matchedNormCand,
                    matchStart = matchedSpan.first,
                    matchEnd = matchedSpan.second,
                )
                // Suppress redundant wider phrase boxes when a tight word box already covers this word
                if (!hasOverlappingBox(boxes, box)) {
                    totalMatches++
                    if (firstSnippet.isEmpty()) firstSnippet = matchedNormCand
                    boxes += box
                }
            }
        }

        if (boxes.isEmpty()) return null
        return LineMatchResult(
            matchCount = totalMatches,
            snippet = firstSnippet,
            matchBoxes = boxes,
        )
    }

    /**
     * Tokenizes [s] into contiguous spans of letters/digits while ALSO splitting across
     * script boundaries (RTL Hebrew vs Latin vs Digits) so glued OCR output like `"hebrewtest"`
     * yields separate tokens cleanly for fuzzy matching.
     */
    internal fun extractScriptAwareTokenSpans(s: String): List<Pair<Int, Int>> {
        if (s.isEmpty()) return emptyList()
        val spans = ArrayList<Pair<Int, Int>>()
        var i = 0
        val n = s.length
        while (i < n) {
            val cat = charScriptCategory(s[i])
            if (cat == 0) {
                i++
                continue
            }
            val start = i
            i++
            while (i < n && charScriptCategory(s[i]) == cat) {
                i++
            }
            spans += (start to i)
        }
        return spans
    }

    private fun charScriptCategory(ch: Char): Int {
        val c = ch.code
        return when {
            c in 0x0590..0x05FF || c in 0x0600..0x06FF -> 1 // RTL
            ch in 'a'..'z' || ch in 'A'..'Z' -> 2           // Latin
            ch.isDigit() -> 3                               // Digit
            ch.isLetter() -> 4                              // Other letter
            else -> 0                                       // Separator / punctuation
        }
    }

    internal fun foldHebrewFinals(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            sb.append(
                when (ch) {
                    '\u05DA' -> '\u05DB' // final kaf -> kaf
                    '\u05DD' -> '\u05DE' // final mem -> mem
                    '\u05DF' -> '\u05E0' // final nun -> nun
                    '\u05E3' -> '\u05E4' // final pe -> pe
                    '\u05E5' -> '\u05E6' // final tsadi -> tsadi
                    else -> ch
                },
            )
        }
        return sb.toString()
    }

    private fun findSpaceCollapsedSpan(
        normCand: String,
        targetNeedle: String,
        foldFinals: Boolean,
    ): Pair<Int, Int>? {
        if (normCand.length < targetNeedle.length) return null
        val compact = StringBuilder(normCand.length)
        val origIndex = IntArray(normCand.length)
        var n = 0
        for (i in normCand.indices) {
            val ch = normCand[i]
            if (ch == ' ') continue
            val mapped = if (foldFinals) {
                when (ch) {
                    '\u05DA' -> '\u05DB'
                    '\u05DD' -> '\u05DE'
                    '\u05DF' -> '\u05E0'
                    '\u05E3' -> '\u05E4'
                    '\u05E5' -> '\u05E6'
                    else -> ch
                }
            } else {
                ch
            }
            compact.append(mapped)
            origIndex[n++] = i
        }
        val idx = compact.indexOf(targetNeedle)
        if (idx < 0) return null
        val startOrig = origIndex[idx]
        val endOrig = origIndex[idx + targetNeedle.length - 1] + 1
        return startOrig to endOrig
    }

    internal fun projectWordSpanToLineBox(
        line: IndexedOcrLine,
        normLine: String,
        matchStart: Int,
        matchEnd: Int,
    ): PdfTextSearchEngine.MatchBox {
        val len = normLine.length.coerceAtLeast(1).toFloat()
        val fStart = (matchStart / len).coerceIn(0f, 1f)
        val fEnd = (matchEnd / len).coerceIn(fStart, 1f)
        val lineW = (line.right - line.left).coerceAtLeast(0.01f)
        val pad = (lineW * 0.05f).coerceAtMost(0.025f)

        val isRtl = containsRtl(normLine)
        val boxL: Float
        val boxR: Float
        if (isRtl) {
            boxR = (line.right - fStart * lineW + pad).coerceAtMost(line.right)
            boxL = (line.right - fEnd * lineW - pad).coerceAtLeast(line.left)
        } else {
            boxL = (line.left + fStart * lineW - pad).coerceAtLeast(line.left)
            boxR = (line.left + fEnd * lineW + pad).coerceAtMost(line.right)
        }
        return PdfTextSearchEngine.MatchBox(
            left = boxL.coerceIn(0f, 1f),
            top = line.top.coerceIn(0f, 1f),
            right = boxR.coerceIn(boxL.coerceIn(0f, 1f), 1f),
            bottom = line.bottom.coerceIn(line.top.coerceIn(0f, 1f), 1f),
            pageAspect = 0f,
        )
    }

    internal fun foldHebrewVisualConfusables(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            sb.append(
                when (ch) {
                    '\u05D3', '\u05E8' -> '\u05E8' // dalet / resh
                    '\u05D4', '\u05D7', '\u05EA' -> '\u05D4' // he / chet / tav
                    '\u05D1', '\u05DB', '\u05DA' -> '\u05DB' // bet / kaf / final kaf
                    '\u05D5', '\u05D9', '\u05DF' -> '\u05D9' // vav / yod / final nun
                    '\u05DE', '\u05DD', '\u05E1' -> '\u05E1' // mem / final mem / samekh
                    '\u05E3' -> '\u05E4' // final pe -> pe
                    '\u05E5' -> '\u05E6' // final tsadi -> tsadi
                    else -> ch
                },
            )
        }
        return sb.toString()
    }

    internal fun isWithinEditDistanceOne(a: String, b: String): Boolean {
        val la = a.length
        val lb = b.length
        if (abs(la - lb) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < la && j < lb) {
            if (a[i] == b[j]) {
                i++
                j++
            } else {
                edits++
                if (edits > 1) return false
                when {
                    // Adjacent transposition counts as 1 edit (Optimal String Alignment)
                    la == lb && i + 1 < la && a[i] == b[j + 1] && a[i + 1] == b[j] -> {
                        i += 2
                        j += 2
                    }
                    la > lb -> i++
                    lb > la -> j++
                    else -> {
                        i++
                        j++
                    }
                }
            }
        }
        if (i < la || j < lb) edits++
        return edits <= 1
    }

    internal fun isWithinEditDistance(a: String, b: String, maxEdits: Int): Boolean {
        if (maxEdits <= 0) return a == b
        if (maxEdits == 1) return isWithinEditDistanceOne(a, b)
        val la = a.length
        val lb = b.length
        if (abs(la - lb) > maxEdits) return false
        // Optimal String Alignment (Damerau-Levenshtein: substitutions, insertions, deletions, adjacent swaps)
        var prev2 = IntArray(lb + 1)
        var prev = IntArray(lb + 1) { it }
        var cur = IntArray(lb + 1)
        for (i in 1..la) {
            cur[0] = i
            var rowMin = cur[0]
            val ca = a[i - 1]
            for (j in 1..lb) {
                val cb = b[j - 1]
                val cost = if (ca == cb) 0 else 1
                var v = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                    v = min(v, prev2[j - 2] + 1)
                }
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxEdits) return false
            val tmp = prev2
            prev2 = prev
            prev = cur
            cur = tmp
        }
        return prev[lb] <= maxEdits
    }

    private fun hasOverlappingBox(
        existing: List<PdfTextSearchEngine.MatchBox>,
        candidate: PdfTextSearchEngine.MatchBox,
    ): Boolean {
        val candArea = max(0.00001f, (candidate.right - candidate.left) * (candidate.bottom - candidate.top))
        for (b in existing) {
            val ix = min(b.right, candidate.right) - max(b.left, candidate.left)
            val iy = min(b.bottom, candidate.bottom) - max(b.top, candidate.top)
            if (ix > 0f && iy > 0f) {
                val inter = ix * iy
                val existingArea = max(0.00001f, (b.right - b.left) * (b.bottom - b.top))
                val minArea = min(candArea, existingArea)
                if (inter / minArea >= 0.55f) return true
            }
        }
        return false
    }

    private fun containsRtl(s: String): Boolean {
        for (ch in s) {
            val c = ch.code
            if (c in 0x0590..0x05FF || c in 0x0600..0x06FF) return true
        }
        return false
    }

    // ---- Zero-Dependency Line-Cache Serialization (Pure JVM + Android) ----

    fun serializeLinesJson(lines: List<IndexedOcrLine>): String {
        if (lines.isEmpty()) return ""
        val sb = StringBuilder(lines.size * 64)
        for (line in lines) {
            sb.append(formatCoord(line.left)).append(',')
                .append(formatCoord(line.top)).append(',')
                .append(formatCoord(line.right)).append(',')
                .append(formatCoord(line.bottom))
            if (line.isPhraseBackup) {
                sb.append(",1")
            }
            sb.append('\t')
            for ((idx, c) in line.candidates.withIndex()) {
                if (idx > 0) sb.append('\u001F')
                sb.append(c.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').replace('\u001F', ' '))
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    fun parseLinesJson(raw: String): List<IndexedOcrLine> {
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<IndexedOcrLine>()
        for (row in raw.lineSequence()) {
            if (row.isEmpty()) continue
            val tab = row.indexOf('\t')
            if (tab <= 0) continue
            val coords = row.substring(0, tab).split(',')
            if (coords.size < 4) continue
            val l = coords[0].toFloatOrNull() ?: continue
            val t = coords[1].toFloatOrNull() ?: continue
            val r = coords[2].toFloatOrNull() ?: continue
            val b = coords[3].toFloatOrNull() ?: continue
            val isPhrase = coords.size >= 5 && coords[4] == "1"
            val cands = row.substring(tab + 1)
                .split('\u001F')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (cands.isNotEmpty()) {
                out += IndexedOcrLine(l, t, r, b, cands, isPhraseBackup = isPhrase)
            }
        }
        return out
    }

    private fun formatCoord(v: Float): String {
        val scaled = (v.coerceIn(0f, 1f) * 10000f).toInt()
        return (scaled / 10000f).toString()
    }
}
