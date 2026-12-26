package com.inkcraft.onyx.data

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
import com.inkcraft.onyx.model.PageRecord
import com.inkcraft.onyx.pen.data.ShapeFactory
import com.inkcraft.onyx.pen.shape.Shape
import java.util.concurrent.ExecutionException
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
 *  - Uses ML Kit's canonical `WritingArea(0, 0)` auto-normalization (`recognizer.recognize(ink)`)
 *    instead of tight ink bounding boxes so letter scale and aspect ratio are never distorted.
 *  - Re-normalizes per-chunk stroke timestamps to clean monotonic milliseconds starting at 0 ms,
 *    preventing Unix-epoch / multi-minute-pause float spikes from confusing ML Kit's RNN.
 *  - Dynamically scales line-band height for both dense lecture notes and large headings/test words.
 *  - Never poisons SQLite cache rows when recognition throws an error, and surfaces concise
 *    diagnostics + per-page recognized-text inspection directly to the Search UI.
 */
object HandwritingOcrEngine {

    const val LANG_HE = "he"
    const val LANG_EN = "en-US"
    val SUPPORTED_LANGUAGES = listOf(LANG_HE, LANG_EN)

    private const val CACHE_FORMAT_VERSION = "v2"
    private const val MAX_CANDIDATES_PER_LINE = 6
    private const val MAX_CHUNKS_PER_PAGE = 96
    private const val MAX_BOXES_PER_PAGE = 14
    private const val MIN_POINT_STEP_SQ = 4.0f // 2.0 px decimation keeps Hebrew & cursive loops crisp
    private const val FIRST_CALL_TIMEOUT_SECONDS = 35L
    private const val CHUNK_TIMEOUT_SECONDS = 15L
    private const val DEFAULT_POINT_STEP_MS = 12L
    private const val DEFAULT_STROKE_GAP_MS = 160L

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
    )

    data class IndexedOcrLine(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val candidates: List<String>,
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

    // ---- Notebook-Wide Cached Offline Handwriting Search ----

    fun searchNotebookHandwriting(
        repository: NoteRepository,
        notebookId: String,
        pages: List<PageRecord>,
        query: String,
        onProgress: ((indexedNow: Int, totalToIndex: Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): List<PdfTextSearchEngine.SearchHit> {
        return searchNotebookHandwritingDetailed(
            repository = repository,
            notebookId = notebookId,
            pages = pages,
            query = query,
            onProgress = onProgress,
            isCancelled = isCancelled,
        ).hits
    }

    fun searchNotebookHandwritingDetailed(
        repository: NoteRepository,
        notebookId: String,
        pages: List<PageRecord>,
        query: String,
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
                            val (pageW, pageH) = resolveEffectivePageDimensions(page, rawStrokes)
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
                            // Avoid repeating the same model-initialization failure on every remaining page
                            break
                        }
                    }
                } finally {
                    runCatching { recognizer.close() }
                }
            }
        }

        // Match normalized query across cached lines for every page
        val hits = ArrayList<PdfTextSearchEngine.SearchHit>()
        var totalLinesIndexed = 0
        for (page in sortedPages) {
            if (isCancelled?.invoke() == true) {
                return HandwritingSearchReport(emptyList(), pagesScanned = sortedPages.size, totalLinesIndexed = totalLinesIndexed)
            }
            val combinedBoxes = ArrayList<PdfTextSearchEngine.MatchBox>()
            var totalCount = 0
            var bestSnippet = ""

            for (lang in targetLangs) {
                val lines = cachesByLang[lang]?.get(page.id).orEmpty()
                totalLinesIndexed += lines.size
                if (lines.isEmpty()) continue
                val matched = matchIndexedLines(lines, normQuery) ?: continue
                if (bestSnippet.isEmpty()) bestSnippet = matched.snippet
                totalCount = max(totalCount, matched.matchCount)
                for (b in matched.matchBoxes) {
                    if (combinedBoxes.size < MAX_BOXES_PER_PAGE && !hasOverlappingBox(combinedBoxes, b)) {
                        combinedBoxes += b
                    }
                }
            }

            if (combinedBoxes.isNotEmpty()) {
                val pageH = page.heightPx.takeIf { it > 0 }?.toFloat() ?: 2480f
                val firstAnchorY = (combinedBoxes.first().top * pageH).coerceAtLeast(0f)
                hits += PdfTextSearchEngine.SearchHit(
                    pageIndex = page.pageIndex,
                    pageId = page.id,
                    matchCount = totalCount.coerceAtLeast(combinedBoxes.size),
                    snippet = bestSnippet,
                    source = PdfTextSearchEngine.MatchSource.HANDWRITING,
                    anchorY = firstAnchorY,
                    matchBoxes = combinedBoxes,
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
     * so the user can inspect or copy the exact text recognized on their current page and see any
     * recognizer error immediately without guesswork.
     */
    fun inspectPageHandwritingOcr(
        repository: NoteRepository,
        page: PageRecord,
        languageTags: List<String>,
    ): PageOcrInspection {
        val shapes = repository.loadPageShapes(page.id)
        val rawStrokes = extractRawInkStrokes(shapes)
        val (pageW, pageH) = resolveEffectivePageDimensions(page, rawStrokes)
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

        return PageOcrInspection(
            pageIndex = page.pageIndex,
            pageWidthPx = pageW,
            pageHeightPx = pageH,
            rawStrokeCount = rawStrokes.size,
            textChunkCount = chunks.size,
            linesByLanguage = linesByLang,
            errorsByLanguage = errorsByLang,
        )
    }

    private fun resolveEffectivePageDimensions(
        page: PageRecord,
        strokes: List<RawInkStroke>,
    ): Pair<Float, Float> {
        var pageW = page.widthPx.takeIf { it > 0 }?.toFloat() ?: 1754f
        var pageH = page.heightPx.takeIf { it > 0 }?.toFloat() ?: 2480f
        if (strokes.isNotEmpty()) {
            var maxX = 0f
            var maxY = 0f
            for (s in strokes) {
                if (s.right > maxX) maxX = s.right
                if (s.bottom > maxY) maxY = s.bottom
            }
            if (maxX > pageW * 1.05f) pageW = maxX
            if (maxY > pageH * 1.05f) pageH = maxY
        }
        return pageW to pageH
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
     *    so Unix-epoch values, missing timestamps, or multi-minute pauses never corrupt temporal RNN features.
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
                val gapMs = if (rawGap in 20L..600L) rawGap else DEFAULT_STROKE_GAP_MS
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
                    val stepMs = if (rawStep in 1L..60L) rawStep else DEFAULT_POINT_STEP_MS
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
     * to maximize speed while catching both Hebrew and English handwritten words.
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
     * Segments full-page strokes into clean horizontal text-line chunks suitable for ML Kit Digital Ink,
     * ignoring highlighters and giant structural dividers/frames, scaling smoothly from dense lecture
     * writing up to large handwritten headings/test words without shattering tall ascenders/descenders.
     */
    fun groupStrokesIntoLineChunks(
        strokes: List<RawInkStroke>,
        pageWidthPx: Float,
        pageHeightPx: Float,
    ): List<StrokeLineChunk> {
        if (strokes.isEmpty() || pageWidthPx <= 1f || pageHeightPx <= 1f) return emptyList()

        // 1. Filter out highlighters & giant structural dividers/frames
        val textStrokes = strokes.filter { s ->
            if (s.shapeType == ShapeFactory.SHAPE_MARKER_SCRIBBLE) return@filter false
            val nw = (s.right - s.left) / pageWidthPx
            val nh = (s.bottom - s.top) / pageHeightPx
            val isWideRule = nw > 0.65f && nh < 0.018f
            val isTallMargin = nh > 0.55f && nw < 0.025f
            val isGiantFrame = nw > 0.55f && nh > 0.35f
            !isWideRule && !isTallMargin && !isGiantFrame
        }
        if (textStrokes.isEmpty()) return emptyList()

        // 2. Estimate typical character height from normalized stroke heights (handles dense notes & large headings)
        val normHeights = textStrokes
            .map { ((it.bottom - it.top) / pageHeightPx).coerceAtLeast(0.004f) }
            .sorted()
        val medianH = normHeights[normHeights.size / 2].coerceIn(0.014f, 0.22f)
        val lineCenterTol = max(medianH * 0.90f, 0.018f)
        val maxLineSpan = max(medianH * 3.2f, 0.11f).coerceAtMost(0.38f)
        val colGapThreshold = max(medianH * 3.8f, 0.14f).coerceAtMost(0.42f)

        // 3. Cluster into vertical lines
        data class LineBand(
            val strokes: MutableList<RawInkStroke>,
            var top: Float,
            var bottom: Float,
        )

        val sortedByY = textStrokes.sortedBy { (it.top + it.bottom) * 0.5f }
        val bands = ArrayList<LineBand>()

        for (s in sortedByY) {
            val sTop = s.top / pageHeightPx
            val sBot = s.bottom / pageHeightPx
            val sCy = (sTop + sBot) * 0.5f
            val sH = (sBot - sTop).coerceAtLeast(0.004f)

            var bestBand: LineBand? = null
            var bestDist = Float.MAX_VALUE
            for (b in bands) {
                val bH = (b.bottom - b.top).coerceAtLeast(0.004f)
                val bCy = (b.top + b.bottom) * 0.5f
                val overlap = min(b.bottom, sBot) - max(b.top, sTop)
                val minH = min(sH, bH)
                val mergedTop = min(b.top, sTop)
                val mergedBot = max(b.bottom, sBot)
                val allowedSpan = max(maxLineSpan, max(sH, bH) * 1.75f).coerceAtMost(0.42f)
                val spanOk = (mergedBot - mergedTop) <= allowedSpan
                val dist = abs(sCy - bCy)
                val sameBand = spanOk && (overlap >= minH * 0.28f || dist <= lineCenterTol)
                if (sameBand && dist < bestDist) {
                    bestDist = dist
                    bestBand = b
                }
            }
            if (bestBand != null) {
                bestBand.strokes += s
                bestBand.top = min(bestBand.top, sTop)
                bestBand.bottom = max(bestBand.bottom, sBot)
            } else {
                bands += LineBand(mutableListOf(s), sTop, sBot)
            }
        }

        // 4. Split each vertical band horizontally on wide column/margin gaps
        val chunks = ArrayList<StrokeLineChunk>(bands.size)
        for (band in bands.sortedBy { it.top }) {
            val byX = band.strokes.sortedBy { it.left }
            val subGroups = ArrayList<MutableList<RawInkStroke>>()
            var curGroup = mutableListOf(byX[0])
            var curMaxRight = byX[0].right / pageWidthPx
            for (i in 1 until byX.size) {
                val s = byX[i]
                val sLeft = s.left / pageWidthPx
                val sRight = s.right / pageWidthPx
                if (sLeft - curMaxRight > colGapThreshold) {
                    subGroups += curGroup
                    curGroup = mutableListOf(s)
                    curMaxRight = sRight
                } else {
                    curGroup += s
                    if (sRight > curMaxRight) curMaxRight = sRight
                }
            }
            subGroups += curGroup

            for (grp in subGroups) {
                if (chunks.size >= MAX_CHUNKS_PER_PAGE) break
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
                chunks += StrokeLineChunk(
                    strokes = ordered,
                    normLeft = (rL / pageWidthPx).coerceIn(0f, 1f),
                    normTop = (rT / pageHeightPx).coerceIn(0f, 1f),
                    normRight = (rR / pageWidthPx).coerceIn(0f, 1f),
                    normBottom = (rB / pageHeightPx).coerceIn(0f, 1f),
                    rawLeft = rL,
                    rawTop = rT,
                    rawRight = rR,
                    rawBottom = rB,
                )
            }
        }
        return chunks
    }

    /**
     * Matches [rawQuery] against a page's [IndexedOcrLine] list using:
     *  1. Exact normalized substring across all top-K candidates
     *  2. Hebrew final/non-final letter folding (kaf, mem, nun, pe, tsadi)
     *  3. Space-collapsed matching for single-word queries (>= 3 chars) split by OCR spacing
     *  4. 1-character Levenshtein fuzzy token tolerance (for queries >= 4 chars)
     */
    fun matchIndexedLines(lines: List<IndexedOcrLine>, rawQuery: String): LineMatchResult? {
        val normQuery = PdfTextSearchEngine.normalizeForSearch(rawQuery)
        if (normQuery.isEmpty() || lines.isEmpty()) return null
        val queryIsRtl = containsRtl(normQuery)
        val foldedQuery = if (queryIsRtl) foldHebrewFinals(normQuery) else normQuery
        val singleWord = !normQuery.contains(' ')

        val boxes = ArrayList<PdfTextSearchEngine.MatchBox>()
        var totalMatches = 0
        var firstSnippet = ""

        for (line in lines) {
            if (boxes.size >= MAX_BOXES_PER_PAGE) break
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

            // Pass 1.5: Hebrew final-letter tolerant exact match (e.g. final mem vs mem)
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

            // Pass 2: 1-character fuzzy word match for messy handwriting (queries >= 4 chars)
            if (matchedSpan == null && normQuery.length >= 4 && singleWord) {
                outer@ for (cand in line.candidates) {
                    val normCand = PdfTextSearchEngine.normalizeForSearch(cand)
                    var pos = 0
                    while (pos < normCand.length) {
                        while (pos < normCand.length && !normCand[pos].isLetterOrDigit()) pos++
                        val start = pos
                        while (pos < normCand.length && normCand[pos].isLetterOrDigit()) pos++
                        if (pos > start) {
                            val token = normCand.substring(start, pos)
                            val cmpToken = if (queryIsRtl) foldHebrewFinals(token) else token
                            if (abs(cmpToken.length - foldedQuery.length) <= 1 &&
                                isWithinEditDistanceOne(cmpToken, foldedQuery)
                            ) {
                                matchedSpan = start to pos
                                matchedNormCand = normCand
                                break@outer
                            }
                        }
                    }
                }
            }

            if (matchedSpan != null && matchedNormCand.isNotEmpty()) {
                totalMatches++
                if (firstSnippet.isEmpty()) firstSnippet = matchedNormCand
                val box = projectWordSpanToLineBox(
                    line = line,
                    normLine = matchedNormCand,
                    matchStart = matchedSpan.first,
                    matchEnd = matchedSpan.second,
                )
                boxes += box
            }
        }

        if (boxes.isEmpty()) return null
        return LineMatchResult(
            matchCount = totalMatches,
            snippet = firstSnippet,
            matchBoxes = boxes,
        )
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

    private fun hasOverlappingBox(
        existing: List<PdfTextSearchEngine.MatchBox>,
        candidate: PdfTextSearchEngine.MatchBox,
    ): Boolean {
        for (b in existing) {
            val ix = min(b.right, candidate.right) - max(b.left, candidate.left)
            val iy = min(b.bottom, candidate.bottom) - max(b.top, candidate.top)
            if (ix > 0f && iy > 0f) {
                val inter = ix * iy
                val area = max(0.00001f, (candidate.right - candidate.left) * (candidate.bottom - candidate.top))
                if (inter / area >= 0.6f) return true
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
                .append(formatCoord(line.bottom)).append('\t')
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
            if (coords.size != 4) continue
            val l = coords[0].toFloatOrNull() ?: continue
            val t = coords[1].toFloatOrNull() ?: continue
            val r = coords[2].toFloatOrNull() ?: continue
            val b = coords[3].toFloatOrNull() ?: continue
            val cands = row.substring(tab + 1)
                .split('\u001F')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (cands.isNotEmpty()) {
                out += IndexedOcrLine(l, t, r, b, cands)
            }
        }
        return out
    }

    private fun formatCoord(v: Float): String {
        val scaled = (v.coerceIn(0f, 1f) * 10000f).toInt()
        return (scaled / 10000f).toString()
    }
}
