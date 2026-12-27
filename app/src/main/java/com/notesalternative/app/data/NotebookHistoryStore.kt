package com.notesalternative.app.data

import android.content.Context
import com.notesalternative.app.model.PageHistory
import com.notesalternative.app.pen.shape.Shape
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.IdentityHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Ultra-compact, per-notebook persistent Undo/Redo history store that survives switching pages,
 * switching notebooks, and completely closing/restarting the app while consuming minimal storage.
 *
 * Compression architecture (`UHS1` = Content-Addressed Deduplicated Delta + RLE + GZIP):
 *  1. Strokes currently on the page (already stored in SQLite `pages.shapes_blob`) are referenced
 *     strictly by 64-bit content hash (`baseHashes`) — ZERO duplicate stroke bytes stored!
 *  2. Only erased, replaced, or undone strokes no longer present on the live page are stored ONCE
 *     in a shared `extraShapes` pool (deduplicated across all Undo/Redo steps!).
 *  3. Each Undo/Redo stack frame is Run-Length Encoded as `(startPoolId, runLength)` pairs
 *     (e.g. a 500-stroke undo step compresses to literally 8 bytes before GZIP).
 *  4. Enforces strict automatic LRU storage budgets: max 40 steps per page, max 1.5 MB per
 *     notebook, and max 20 MB across the entire device.
 */
object NotebookHistoryStore {

    const val CONTINUOUS_PAGE_KEY = "__continuous__"
    const val MAX_PERSISTED_DEPTH = 40
    const val MAX_NOTEBOOK_HISTORY_BYTES = 1_500_000L
    const val MAX_GLOBAL_HISTORY_BYTES = 20_000_000L

    private const val DIR_NAME = "undo_history"
    private const val FILE_EXT = ".uhist"
    private const val MAGIC_UHS1 = 0x55485331 // "UHS1"
    private const val FORMAT_VERSION = 1

    private val ioLock = Any()

    // ---- Pure JVM-testable Delta Codec ----

    /**
     * Encodes `(currentShapes, snapshot)` into a tiny GZIP-compressed content-addressed delta blob.
     * Returns an empty array if [snapshot] has no Undo or Redo states.
     */
    fun encodeDeltaHistory(
        currentShapes: List<Shape>,
        snapshot: PageHistory.Snapshot<Shape>?,
        maxDepth: Int = MAX_PERSISTED_DEPTH,
    ): ByteArray {
        if (snapshot == null || snapshot.isEmpty()) return ByteArray(0)
        val safeMax = maxDepth.coerceAtLeast(1)
        val undoStates = trimTail(snapshot.undoStates, safeMax)
        val redoStates = trimTail(snapshot.redoStates, safeMax)
        if (undoStates.isEmpty() && redoStates.isEmpty()) return ByteArray(0)

        val baseCount = currentShapes.size
        val baseHashes = LongArray(baseCount)
        val identityToBaseId = IdentityHashMap<Shape, Int>(baseCount * 2)
        val hashToBaseIds = HashMap<Long, MutableList<Int>>(baseCount * 2)

        for (i in 0 until baseCount) {
            val s = currentShapes[i]
            val h = ShapeCodec.computeShapeHash64(s)
            baseHashes[i] = h
            identityToBaseId[s] = i
            hashToBaseIds.getOrPut(h) { ArrayList(2) }.add(i)
        }

        val extraShapes = ArrayList<Shape>()
        val extraIdentityToId = IdentityHashMap<Shape, Int>()
        val extraHashToId = HashMap<Long, Int>()

        fun mapStateToPoolIds(state: List<Shape>): IntArray {
            if (state.isEmpty()) return IntArray(0)
            val ids = IntArray(state.size)
            // Track per-state consumption of duplicate hashes in base pool
            val hashUsageOffset = HashMap<Long, Int>()
            for (i in state.indices) {
                val s = state[i]
                val byIdentity = identityToBaseId[s]
                if (byIdentity != null) {
                    ids[i] = byIdentity
                    continue
                }
                val extraByIdentity = extraIdentityToId[s]
                if (extraByIdentity != null) {
                    ids[i] = extraByIdentity
                    continue
                }
                val h = ShapeCodec.computeShapeHash64(s)
                val baseCandidates = hashToBaseIds[h]
                if (baseCandidates != null) {
                    val used = hashUsageOffset[h] ?: 0
                    if (used < baseCandidates.size) {
                        hashUsageOffset[h] = used + 1
                        ids[i] = baseCandidates[used]
                        continue
                    }
                }
                val existingExtra = extraHashToId[h]
                if (existingExtra != null) {
                    ids[i] = existingExtra
                } else {
                    val newId = baseCount + extraShapes.size
                    extraShapes += s
                    extraIdentityToId[s] = newId
                    extraHashToId[h] = newId
                    ids[i] = newId
                }
            }
            return ids
        }

        val undoIdLists = undoStates.map { mapStateToPoolIds(it) }
        val redoIdLists = redoStates.map { mapStateToPoolIds(it) }
        val extraBlob = ShapeCodec.encodeShapesRaw(extraShapes)

        val baos = ByteArrayOutputStream(1024 + extraBlob.size / 2)
        GZIPOutputStream(baos).use { gz ->
            DataOutputStream(gz).use { out ->
                out.writeInt(MAGIC_UHS1)
                out.writeInt(FORMAT_VERSION)
                out.writeInt(baseCount)
                for (h in baseHashes) {
                    out.writeLong(h)
                }
                out.writeInt(extraBlob.size)
                if (extraBlob.isNotEmpty()) {
                    out.write(extraBlob)
                }
                writeEncodedStates(out, undoIdLists)
                writeEncodedStates(out, redoIdLists)
                out.flush()
            }
        }
        return baos.toByteArray()
    }

    /**
     * Decodes a `UHS1` delta history blob against [currentShapes] loaded from SQLite.
     * Returns `null` if the blob is corrupt or if [currentShapes] no longer matches the saved base
     * fingerprint (for example after an external backup restore), preventing any stale corruption.
     */
    fun decodeDeltaHistory(
        bytes: ByteArray,
        currentShapes: List<Shape>,
    ): PageHistory.Snapshot<Shape>? {
        if (bytes.size < 10) return null
        return runCatching {
            DataInputStream(BufferedInputStream(GZIPInputStream(ByteArrayInputStream(bytes)))).use { input ->
                val magic = input.readInt()
                val version = input.readInt()
                if (magic != MAGIC_UHS1 || version != FORMAT_VERSION) return null

                val baseCount = input.readInt()
                if (baseCount != currentShapes.size || baseCount < 0 || baseCount > 250_000) {
                    return null
                }
                val baseHashes = LongArray(baseCount) { input.readLong() }

                // Match currentShapes by exact content hash (order-insensitive across continuous page saves!)
                val buckets = HashMap<Long, ArrayDeque<Shape>>(baseCount * 2)
                for (s in currentShapes) {
                    val h = ShapeCodec.computeShapeHash64(s)
                    buckets.getOrPut(h) { ArrayDeque() }.addLast(s)
                }
                val basePool = ArrayList<Shape>(baseCount)
                for (h in baseHashes) {
                    val matched = buckets[h]?.removeFirstOrNull() ?: return null
                    basePool += matched
                }

                val extraLen = input.readInt()
                if (extraLen < 0 || extraLen > 32 * 1024 * 1024) return null
                val extraPool: List<Shape> = if (extraLen > 0) {
                    val extraBlob = ByteArray(extraLen)
                    input.readFully(extraBlob)
                    ShapeCodec.decodeShapes(extraBlob)
                } else {
                    emptyList()
                }

                val pool = ArrayList<Shape>(basePool.size + extraPool.size).apply {
                    addAll(basePool)
                    addAll(extraPool)
                }
                val undoStates = readEncodedStates(input, pool) ?: return null
                val redoStates = readEncodedStates(input, pool) ?: return null
                if (undoStates.isEmpty() && redoStates.isEmpty()) return null
                PageHistory.Snapshot(undoStates, redoStates)
            }
        }.getOrNull()
    }

    private fun writeEncodedStates(out: DataOutputStream, states: List<IntArray>) {
        out.writeInt(states.size)
        for (ids in states) {
            if (ids.isEmpty()) {
                out.writeInt(0)
                continue
            }
            // Compress consecutive runs: (startId, runLength)
            val runs = ArrayList<Long>(8)
            var runStart = ids[0]
            var runLen = 1
            for (i in 1 until ids.size) {
                if (ids[i] == runStart + runLen) {
                    runLen++
                } else {
                    runs += (runStart.toLong() shl 32) or (runLen.toLong() and 0xFFFFFFFFL)
                    runStart = ids[i]
                    runLen = 1
                }
            }
            runs += (runStart.toLong() shl 32) or (runLen.toLong() and 0xFFFFFFFFL)
            out.writeInt(runs.size)
            for (packed in runs) {
                out.writeInt((packed ushr 32).toInt())
                out.writeInt((packed and 0xFFFFFFFFL).toInt())
            }
        }
    }

    private fun readEncodedStates(input: DataInputStream, pool: List<Shape>): List<List<Shape>>? {
        val stateCount = input.readInt()
        if (stateCount < 0 || stateCount > 500) return null
        val out = ArrayList<List<Shape>>(stateCount)
        val poolSize = pool.size
        for (s in 0 until stateCount) {
            val runCount = input.readInt()
            if (runCount < 0 || runCount > 250_000) return null
            val shapes = ArrayList<Shape>()
            for (r in 0 until runCount) {
                val startId = input.readInt()
                val runLen = input.readInt()
                if (startId < 0 || runLen <= 0 || startId + runLen > poolSize) return null
                for (k in 0 until runLen) {
                    shapes += pool[startId + k]
                }
            }
            out += shapes
        }
        return out
    }

    private fun <T> trimTail(list: List<T>?, maxCount: Int): List<T> {
        if (list.isNullOrEmpty()) return emptyList()
        return if (list.size <= maxCount) list else list.subList(list.size - maxCount, list.size)
    }

    // ---- Disk Persistence & Automatic LRU Storage Budgets ----

    private fun rootDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME)

    private fun notebookDir(root: File, notebookId: String): File =
        File(root, sanitizeKey(notebookId))

    private fun historyFile(root: File, notebookId: String, pageKey: String): File =
        File(notebookDir(root, notebookId), "${sanitizeKey(pageKey)}$FILE_EXT")

    private fun sanitizeKey(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }

    fun saveHistory(
        context: Context,
        notebookId: String,
        pageKey: String,
        currentShapes: List<Shape>,
        snapshot: PageHistory.Snapshot<Shape>?,
    ) {
        saveHistoryInRoot(rootDir(context), notebookId, pageKey, currentShapes, snapshot)
    }

    internal fun saveHistoryInRoot(
        root: File,
        notebookId: String,
        pageKey: String,
        currentShapes: List<Shape>,
        snapshot: PageHistory.Snapshot<Shape>?,
        maxNotebookBytes: Long = MAX_NOTEBOOK_HISTORY_BYTES,
        maxGlobalBytes: Long = MAX_GLOBAL_HISTORY_BYTES,
    ) = synchronized(ioLock) {
        val encoded = encodeDeltaHistory(currentShapes, snapshot)
        val nbDir = notebookDir(root, notebookId)
        val target = historyFile(root, notebookId, pageKey)
        if (encoded.isEmpty()) {
            runCatching { target.delete() }
            cleanupEmptyDir(nbDir)
            return@synchronized
        }
        if (!nbDir.exists()) nbDir.mkdirs()
        val tmp = File(nbDir, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { it.write(encoded) }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            t.printStackTrace()
            return@synchronized
        }
        enforceBudgetsLocked(root, nbDir, protectedFile = target, maxNotebookBytes = maxNotebookBytes, maxGlobalBytes = maxGlobalBytes)
    }

    fun loadHistory(
        context: Context,
        notebookId: String,
        pageKey: String,
        currentShapes: List<Shape>,
    ): PageHistory.Snapshot<Shape>? {
        return loadHistoryFromRoot(rootDir(context), notebookId, pageKey, currentShapes)
    }

    internal fun loadHistoryFromRoot(
        root: File,
        notebookId: String,
        pageKey: String,
        currentShapes: List<Shape>,
    ): PageHistory.Snapshot<Shape>? = synchronized(ioLock) {
        val f = historyFile(root, notebookId, pageKey)
        if (!f.exists() || !f.isFile) return@synchronized null
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@synchronized null
        val decoded = decodeDeltaHistory(bytes, currentShapes)
        if (decoded != null) {
            runCatching { f.setLastModified(System.currentTimeMillis()) }
        } else {
            // Stale / external-restore mismatch -> remove immediately so it wastes 0 bytes
            runCatching { f.delete() }
            cleanupEmptyDir(f.parentFile)
        }
        decoded
    }

    fun deletePageHistory(context: Context, notebookId: String, pageKey: String) = synchronized(ioLock) {
        val f = historyFile(rootDir(context), notebookId, pageKey)
        runCatching { f.delete() }
        cleanupEmptyDir(f.parentFile)
    }

    fun deleteNotebookHistory(context: Context, notebookId: String) = synchronized(ioLock) {
        val nbDir = notebookDir(rootDir(context), notebookId)
        runCatching { nbDir.deleteRecursively() }
    }

    fun pruneOrphanNotebookHistories(context: Context, activeNotebookIds: Set<String>): Int = synchronized(ioLock) {
        val root = rootDir(context)
        if (!root.exists()) return@synchronized 0
        val safeActive = activeNotebookIds.mapTo(HashSet()) { sanitizeKey(it) }
        var removed = 0
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name !in safeActive) {
                if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                    removed++
                }
            }
        }
        removed
    }

    fun computeNotebookHistoryBytes(context: Context, notebookId: String): Long = synchronized(ioLock) {
        val nbDir = notebookDir(rootDir(context), notebookId)
        if (!nbDir.exists()) return@synchronized 0L
        nbDir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    }

    fun computeTotalHistoryBytes(context: Context): Long = synchronized(ioLock) {
        val root = rootDir(context)
        if (!root.exists()) return@synchronized 0L
        collectHistoryFiles(root).sumOf { it.length() }
    }

    private fun enforceBudgetsLocked(
        root: File,
        nbDir: File,
        protectedFile: File,
        maxNotebookBytes: Long,
        maxGlobalBytes: Long,
    ) {
        // 1. Per-notebook LRU cap
        val nbFiles = nbDir.listFiles()?.filter { it.isFile && it.name.endsWith(FILE_EXT) }.orEmpty()
        var nbTotal = nbFiles.sumOf { it.length() }
        if (nbTotal > maxNotebookBytes && nbFiles.size > 1) {
            for (f in nbFiles.sortedBy { it.lastModified() }) {
                if (nbTotal <= maxNotebookBytes) break
                if (f.absolutePath == protectedFile.absolutePath) continue
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    nbTotal -= len
                }
            }
        }

        // 2. Global LRU cap across all notebooks
        val allFiles = collectHistoryFiles(root)
        var globalTotal = allFiles.sumOf { it.length() }
        if (globalTotal > maxGlobalBytes && allFiles.size > 1) {
            for (f in allFiles.sortedBy { it.lastModified() }) {
                if (globalTotal <= maxGlobalBytes) break
                if (f.absolutePath == protectedFile.absolutePath) continue
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    globalTotal -= len
                    cleanupEmptyDir(f.parentFile)
                }
            }
        }
    }

    private fun collectHistoryFiles(root: File): List<File> {
        val out = ArrayList<File>()
        root.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                child.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(FILE_EXT)) {
                        out += f
                    }
                }
            }
        }
        return out
    }

    private fun cleanupEmptyDir(dir: File?) {
        if (dir != null && dir.isDirectory && dir.listFiles().isNullOrEmpty()) {
            runCatching { dir.delete() }
        }
    }
}
