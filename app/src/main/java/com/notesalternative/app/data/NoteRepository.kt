package com.notesalternative.app.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.StatFs
import com.notesalternative.app.model.AppStorageSummary
import com.notesalternative.app.model.CompactResult
import com.notesalternative.app.model.FolderRecord
import com.notesalternative.app.model.FolderTreeHelper
import com.notesalternative.app.model.NotebookRecord
import com.notesalternative.app.model.NotebookScrollMode
import com.notesalternative.app.model.NotebookStorageItem
import com.notesalternative.app.model.PageHeadingRecord
import com.notesalternative.app.model.PageImage
import com.notesalternative.app.model.PageOutlineHelper
import com.notesalternative.app.model.PageRecord
import com.notesalternative.app.model.PageTemplate
import com.notesalternative.app.model.StorageStatsFormatter
import com.notesalternative.app.model.StudyTape
import com.notesalternative.app.pen.shape.Shape
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Thread-safe SQLite repository for folders, notebooks (including PDF notebooks),
 * pages, embedded images/snips, and binary-encoded Onyx Shapes, with optional automatic
 * syncing to a user-chosen Default Notebook Save Folder (SAF).
 */
class NoteRepository private constructor(private val appContext: Context) {

    private var dbHelper = NoteDatabase(appContext)
    private val syncExecutor = Executors.newSingleThreadScheduledExecutor()
    private val pendingSyncTasks = ConcurrentHashMap<String, ScheduledFuture<*>>()

    val pdfStorageDir: File
        get() = File(appContext.filesDir, "pdfs").apply { mkdirs() }

    val imageStorageDir: File
        get() = File(appContext.filesDir, "images").apply { mkdirs() }

    @Synchronized
    fun getDatabaseFile(): File = appContext.getDatabasePath(NoteDatabase.DB_NAME)

    @Synchronized
    fun checkpointForBackup() {
        runCatching {
            dbHelper.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
    }

    @Synchronized
    fun analyzeStorageUsage(context: Context = appContext): AppStorageSummary {
        val db = dbHelper.readableDatabase

        // 1. Device free / total space
        var deviceTotal = 0L
        var deviceFree = 0L
        runCatching {
            val stat = StatFs(appContext.filesDir.absolutePath)
            deviceTotal = stat.totalBytes
            deviceFree = stat.availableBytes
        }

        // 2. Database + WAL/SHM bytes
        val dbFile = getDatabaseFile()
        val databaseBytes = if (dbFile.exists()) dbFile.length() else 0L
        val walFile = File("${dbFile.absolutePath}-wal")
        val shmFile = File("${dbFile.absolutePath}-shm")
        val walAndShmBytes = (if (walFile.exists()) walFile.length() else 0L) +
            (if (shmFile.exists()) shmFile.length() else 0L)

        // 3. Folder map for clean breadcrumb labels
        val folderNames = mutableMapOf<String, String>()
        val folderParents = mutableMapOf<String, String?>()
        db.rawQuery("SELECT id, parent_id, name FROM folders", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val parentId = if (c.isNull(1)) null else c.getString(1)
                val name = c.getString(2)
                folderNames[id] = name
                folderParents[id] = parentId
            }
        }
        fun resolveFolderPath(folderId: String?): String {
            if (folderId.isNullOrBlank()) return "Home"
            val parts = mutableListOf<String>()
            val visited = mutableSetOf<String>()
            var cur: String? = folderId
            while (cur != null && cur !in visited) {
                visited += cur
                val nm = folderNames[cur] ?: break
                parts += nm
                cur = folderParents[cur]
            }
            return if (parts.isEmpty()) "Home" else parts.asReversed().joinToString(" / ")
        }

        // 4. Referenced page images, heading previews & per-notebook image bytes
        val imageBytesByNotebook = mutableMapOf<String, Long>()
        val referencedImageNames = mutableSetOf<String>()
        db.rawQuery(
            """
            SELECT p.notebook_id, pi.file_path
            FROM page_images pi
            INNER JOIN pages p ON p.id = pi.page_id
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val nbId = c.getString(0)
                val path = c.getString(1) ?: continue
                val f = File(path)
                referencedImageNames += f.name
                if (f.exists() && f.isFile) {
                    imageBytesByNotebook[nbId] = (imageBytesByNotebook[nbId] ?: 0L) + f.length()
                }
            }
        }
        db.rawQuery(
            "SELECT notebook_id, preview_path FROM page_headings WHERE preview_path IS NOT NULL",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val nbId = c.getString(0)
                val path = c.getString(1) ?: continue
                val f = File(path)
                referencedImageNames += f.name
                if (f.exists() && f.isFile) {
                    imageBytesByNotebook[nbId] = (imageBytesByNotebook[nbId] ?: 0L) + f.length()
                }
            }
        }

        var imagesDirBytes = 0L
        var orphanImageCount = 0
        var orphanImageBytes = 0L
        imageStorageDir.listFiles()?.forEach { f ->
            if (f.isFile) {
                val len = f.length()
                imagesDirBytes += len
                if (f.name !in referencedImageNames) {
                    orphanImageCount++
                    orphanImageBytes += len
                }
            }
        }

        // 5. Per-notebook ink + PDF sizes
        val notebookItems = mutableListOf<NotebookStorageItem>()
        var trashedNotebookBytes = 0L
        db.rawQuery(
            """
            SELECT n.id, n.title, n.folder_id, n.pdf_path, n.deleted_at,
                   COUNT(p.id) AS page_cnt,
                   COALESCE(SUM(LENGTH(p.shapes_blob)), 0) AS ink_bytes
            FROM notebooks n
            LEFT JOIN pages p ON p.notebook_id = n.id
            GROUP BY n.id
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val title = c.getString(1)
                val folderId = if (c.isNull(2)) null else c.getString(2)
                val pdfPath = if (c.isNull(3)) null else c.getString(3)
                val trashed = c.getLong(4) > 0L
                val pageCnt = c.getInt(5)
                val inkBytes = c.getLong(6).coerceAtLeast(0L)
                val imgBytes = imageBytesByNotebook[id] ?: 0L
                val pdfBytes = if (!pdfPath.isNullOrBlank()) {
                    val f = File(pdfPath)
                    if (f.exists() && f.isFile) f.length() else 0L
                } else {
                    0L
                }
                val item = NotebookStorageItem(
                    notebookId = id,
                    title = title,
                    folderPath = resolveFolderPath(folderId),
                    pageCount = pageCnt,
                    inkBytes = inkBytes,
                    imageBytes = imgBytes,
                    pdfBytes = pdfBytes,
                    isTrashed = trashed,
                )
                notebookItems += item
                if (trashed) {
                    trashedNotebookBytes += item.totalBytes
                }
            }
        }

        var pdfsDirBytes = 0L
        pdfStorageDir.listFiles()?.forEach { f ->
            if (f.isFile) pdfsDirBytes += f.length()
        }

        // 6. Thumbnail & temp cache directory breakdown
        val cacheRoot = context.applicationContext.cacheDir
        val thumbsDir = File(cacheRoot, "thumbs")
        val thumbCacheBytes = computeDirBytes(thumbsDir)
        var tempCacheBytes = 0L
        cacheRoot.listFiles()?.forEach { entry ->
            if (entry.name != "thumbs") {
                tempCacheBytes += computeDirBytes(entry)
            }
        }

        return AppStorageSummary(
            deviceTotalBytes = deviceTotal,
            deviceFreeBytes = deviceFree,
            databaseBytes = databaseBytes,
            walAndShmBytes = walAndShmBytes,
            imagesBytes = imagesDirBytes,
            pdfsBytes = pdfsDirBytes,
            thumbCacheBytes = thumbCacheBytes,
            tempCacheBytes = tempCacheBytes,
            orphanImageCount = orphanImageCount,
            orphanImageBytes = orphanImageBytes,
            trashedItemCount = countTrashedItems(),
            trashedNotebookBytes = trashedNotebookBytes,
            notebooks = StorageStatsFormatter.sortNotebooksBySizeDesc(notebookItems),
        )
    }

    fun clearAppCaches(context: Context = appContext): Long {
        NotebookThumbnailCache.clearMemoryCache()
        val cacheRoot = context.applicationContext.cacheDir
        var freed = 0L
        cacheRoot.listFiles()?.forEach { entry ->
            freed += deleteRecursivelyCountingBytes(entry)
        }
        return freed
    }

    @Synchronized
    fun compactDatabaseAndCleanOrphans(): CompactResult {
        val db = dbHelper.writableDatabase
        val dbFile = getDatabaseFile()
        val walFile = File("${dbFile.absolutePath}-wal")
        val shmFile = File("${dbFile.absolutePath}-shm")

        fun currentDbTotal(): Long {
            return (if (dbFile.exists()) dbFile.length() else 0L) +
                (if (walFile.exists()) walFile.length() else 0L) +
                (if (shmFile.exists()) shmFile.length() else 0L)
        }

        val beforeBytes = currentDbTotal()

        // 1. Delete unreferenced orphan images & PDFs
        val referencedImages = mutableSetOf<String>()
        db.rawQuery("SELECT file_path FROM page_images", null).use { c ->
            while (c.moveToNext()) {
                val p = c.getString(0) ?: continue
                referencedImages += File(p).name
            }
        }
        db.rawQuery("SELECT preview_path FROM page_headings WHERE preview_path IS NOT NULL", null).use { c ->
            while (c.moveToNext()) {
                val p = c.getString(0) ?: continue
                referencedImages += File(p).name
            }
        }
        val referencedPdfs = mutableSetOf<String>()
        val activeNotebookIds = mutableSetOf<String>()
        db.rawQuery("SELECT id, pdf_path FROM notebooks", null).use { c ->
            while (c.moveToNext()) {
                activeNotebookIds += c.getString(0)
                val p = c.getString(1) ?: continue
                referencedPdfs += File(p).name
            }
        }

        var orphanCount = NotebookHistoryStore.pruneOrphanNotebookHistories(appContext, activeNotebookIds)
        var orphanBytes = 0L
        imageStorageDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name !in referencedImages) {
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    orphanCount++
                    orphanBytes += len
                }
            }
        }
        pdfStorageDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name !in referencedPdfs) {
                val len = f.length()
                PdfPageRenderer.evictPdf(f.absolutePath)
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    orphanCount++
                    orphanBytes += len
                }
            }
        }

        // 2. Checkpoint WAL + VACUUM outside any transaction to physically shrink SQLite file
        runCatching {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
        runCatching {
            db.execSQL("VACUUM")
        }
        runCatching {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }

        val afterBytes = currentDbTotal()
        return CompactResult(
            dbBeforeBytes = beforeBytes,
            dbAfterBytes = afterBytes,
            orphanFilesRemoved = orphanCount,
            orphanBytesReclaimed = orphanBytes,
        )
    }

    private fun computeDirBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        file.listFiles()?.forEach { child ->
            total += computeDirBytes(child)
        }
        return total
    }

    private fun deleteRecursivelyCountingBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) {
            val len = file.length()
            return if (runCatching { file.delete() }.getOrDefault(false)) len else 0L
        }
        var freed = 0L
        file.listFiles()?.forEach { child ->
            freed += deleteRecursivelyCountingBytes(child)
        }
        runCatching { file.delete() }
        return freed
    }

    @Synchronized
    fun replaceAllDataFromStaging(
        stagedDbFile: File,
        stagedImagesDir: File,
        stagedPdfsDir: File,
    ) {
        val dbFile = getDatabaseFile()
        runCatching { dbHelper.close() }
        runCatching { File("${dbFile.absolutePath}-wal").delete() }
        runCatching { File("${dbFile.absolutePath}-shm").delete() }
        dbFile.parentFile?.mkdirs()
        stagedDbFile.copyTo(dbFile, overwrite = true)

        // Replace embedded images & PDFs cleanly
        imageStorageDir.listFiles()?.forEach { runCatching { it.delete() } }
        stagedImagesDir.listFiles()?.forEach { f ->
            if (f.isFile) f.copyTo(File(imageStorageDir, f.name), overwrite = true)
        }
        pdfStorageDir.listFiles()?.forEach { f ->
            PdfPageRenderer.evictPdf(f.absolutePath)
            runCatching { f.delete() }
        }
        stagedPdfsDir.listFiles()?.forEach { f ->
            if (f.isFile) f.copyTo(File(pdfStorageDir, f.name), overwrite = true)
        }

        // Reopen database & rebase any restored file paths to this device's filesDir
        dbHelper = NoteDatabase(appContext)
        rebaseRestoredMediaPaths()
    }

    private fun rebaseRestoredMediaPaths() {
        val db = dbHelper.writableDatabase
        val pdfUpdates = mutableListOf<Pair<String, String>>()
        db.rawQuery("SELECT id, pdf_path FROM notebooks WHERE pdf_path IS NOT NULL", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val oldPath = c.getString(1) ?: continue
                val rebased = File(pdfStorageDir, File(oldPath).name).absolutePath
                if (rebased != oldPath && File(rebased).exists()) {
                    pdfUpdates += id to rebased
                }
            }
        }
        val imgUpdates = mutableListOf<Pair<String, String>>()
        db.rawQuery("SELECT id, file_path FROM page_images", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val oldPath = c.getString(1) ?: continue
                val rebased = File(imageStorageDir, File(oldPath).name).absolutePath
                if (rebased != oldPath && File(rebased).exists()) {
                    imgUpdates += id to rebased
                }
            }
        }
        val headingUpdates = mutableListOf<Pair<String, String>>()
        db.rawQuery("SELECT id, preview_path FROM page_headings WHERE preview_path IS NOT NULL", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val oldPath = c.getString(1) ?: continue
                val rebased = File(imageStorageDir, File(oldPath).name).absolutePath
                if (rebased != oldPath && File(rebased).exists()) {
                    headingUpdates += id to rebased
                }
            }
        }
        if (pdfUpdates.isEmpty() && imgUpdates.isEmpty() && headingUpdates.isEmpty()) return
        db.beginTransaction()
        try {
            for ((id, path) in pdfUpdates) {
                db.update("notebooks", ContentValues().apply { put("pdf_path", path) }, "id = ?", arrayOf(id))
            }
            for ((id, path) in imgUpdates) {
                db.update("page_images", ContentValues().apply { put("file_path", path) }, "id = ?", arrayOf(id))
            }
            for ((id, path) in headingUpdates) {
                db.update("page_headings", ContentValues().apply { put("preview_path", path) }, "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun ensureStarterNotebook(): NotebookRecord {
        val existing = listNotebooks(null)
        if (existing.isNotEmpty()) return existing.first()
        return createNotebook(
            title = "Quick Notes",
            folderId = null,
            template = PageTemplate.LINED,
        )
    }

    @Synchronized
    fun listFolders(): List<FolderRecord> {
        val out = mutableListOf<FolderRecord>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT f.id, f.name, f.created_at,
                   (SELECT COUNT(*) FROM notebooks n WHERE n.folder_id = f.id AND n.deleted_at = 0) AS nb_count,
                   f.parent_id,
                   (SELECT COUNT(*) FROM folders c WHERE c.parent_id = f.id AND c.deleted_at = 0) AS sub_count
            FROM folders f
            WHERE f.deleted_at = 0
            ORDER BY f.name COLLATE NOCASE ASC
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out += FolderRecord(
                    id = c.getString(0),
                    name = c.getString(1),
                    createdAt = c.getLong(2),
                    notebookCount = c.getInt(3),
                    deletedAt = 0L,
                    parentId = if (c.isNull(4)) null else c.getString(4),
                    subfolderCount = c.getInt(5),
                )
            }
        }
        return out
    }

    @Synchronized
    fun listChildFolders(parentId: String?): List<FolderRecord> {
        val all = listFolders()
        return if (parentId == null) {
            all.filter { it.parentId == null }
        } else {
            all.filter { it.parentId == parentId }
        }
    }

    @Synchronized
    fun getFolder(folderId: String): FolderRecord? {
        return listFolders().firstOrNull { it.id == folderId }
    }

    @Synchronized
    fun listTrashedFolders(): List<FolderRecord> {
        val out = mutableListOf<FolderRecord>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT f.id, f.name, f.created_at,
                   (SELECT COUNT(*) FROM notebooks n WHERE n.folder_id = f.id) AS nb_count,
                   f.deleted_at,
                   f.parent_id,
                   (SELECT COUNT(*) FROM folders c WHERE c.parent_id = f.id) AS sub_count
            FROM folders f
            WHERE f.deleted_at > 0
            ORDER BY f.deleted_at DESC
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out += FolderRecord(
                    id = c.getString(0),
                    name = c.getString(1),
                    createdAt = c.getLong(2),
                    notebookCount = c.getInt(3),
                    deletedAt = c.getLong(4),
                    parentId = if (c.isNull(5)) null else c.getString(5),
                    subfolderCount = c.getInt(6),
                )
            }
        }
        return out
    }

    @Synchronized
    fun createFolder(name: String, parentId: String? = null): FolderRecord {
        val trimmed = name.trim().ifEmpty { "Folder" }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        dbHelper.writableDatabase.insertOrThrow("folders", null, ContentValues().apply {
            put("id", id)
            if (parentId != null) put("parent_id", parentId) else putNull("parent_id")
            put("name", trimmed)
            put("created_at", now)
        })
        return FolderRecord(id, trimmed, now, 0, 0L, parentId, 0)
    }

    @Synchronized
    fun findOrCreateFolder(name: String, parentId: String? = null): FolderRecord {
        val trimmed = name.trim()
        val existing = listFolders().firstOrNull {
            it.parentId == parentId && it.name.equals(trimmed, ignoreCase = true)
        }
        return existing ?: createFolder(trimmed, parentId)
    }

    /**
     * Walks or creates an arbitrary-depth nested folder path (e.g. `["School", "Year 1", "Calculus 2"]`)
     * starting from [startParentId] (null = Library root) and returns the leaf [FolderRecord].
     */
    @Synchronized
    fun findOrCreateFolderPath(
        segments: List<String>,
        startParentId: String? = null,
    ): FolderRecord? {
        var currentParentId = startParentId
        var lastFolder: FolderRecord? = null
        for (rawSeg in segments) {
            val clean = rawSeg.trim()
            if (clean.isEmpty()) continue
            val next = findOrCreateFolder(clean, currentParentId)
            currentParentId = next.id
            lastFolder = next
        }
        return lastFolder
    }

    @Synchronized
    fun moveFolderToParent(folderId: String, newParentId: String?): Boolean {
        val all = listFolders()
        if (!FolderTreeHelper.canMoveFolder(folderId, newParentId, all)) {
            return false
        }
        dbHelper.writableDatabase.update(
            "folders",
            ContentValues().apply {
                if (newParentId != null) put("parent_id", newParentId) else putNull("parent_id")
            },
            "id = ?",
            arrayOf(folderId),
        )
        syncNotebooksInFolderSubtreeAsync(folderId)
        return true
    }

    @Synchronized
    fun moveFoldersToParent(folderIds: List<String>, newParentId: String?): Int {
        var moved = 0
        for (fId in folderIds.distinct()) {
            if (moveFolderToParent(fId, newParentId)) {
                moved++
            }
        }
        return moved
    }

    @Synchronized
    fun deleteFolders(folderIds: List<String>): Int {
        val distinct = folderIds.distinct()
        if (distinct.isEmpty()) return 0
        val all = listFolders()
        // Avoid redundant deletes if both a parent folder and one of its descendants were selected
        val selectedSet = distinct.toSet()
        val byId = all.associateBy { it.id }
        val topLevelSelected = distinct.filter { fId ->
            val chain = FolderTreeHelper.buildFolderChain(fId, byId)
            chain.dropLast(1).none { it.id in selectedSet }
        }
        var deleted = 0
        for (fId in topLevelSelected) {
            deleteFolder(fId)
            deleted++
        }
        return deleted
    }

    /**
     * Collects all active notebooks inside [folderId] and every nested descendant subfolder.
     */
    @Synchronized
    fun listNotebooksInFolderSubtree(folderId: String): List<NotebookRecord> {
        val subtreeIds = FolderTreeHelper.collectSubtreeFolderIds(folderId, listFolders())
        val out = mutableListOf<NotebookRecord>()
        val seen = HashSet<String>()
        for (fId in subtreeIds) {
            for (nb in listNotebooks(fId)) {
                if (seen.add(nb.id)) {
                    out += nb
                }
            }
        }
        return out
    }

    @Synchronized
    fun renameFolder(folderId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        dbHelper.writableDatabase.update(
            "folders",
            ContentValues().apply { put("name", trimmed) },
            "id = ?",
            arrayOf(folderId),
        )
        syncNotebooksInFolderSubtreeAsync(folderId)
    }

    private fun syncNotebooksInFolderSubtreeAsync(folderId: String) {
        if (StorageSettings.getNotebookFolderUri(appContext) == null) return
        val subtreeIds = FolderTreeHelper.collectSubtreeFolderIds(folderId, listFolders())
        val ids = mutableListOf<String>()
        for (fId in subtreeIds) {
            ids += listNotebooks(fId).map { it.id }
        }
        if (ids.isEmpty()) return
        syncExecutor.execute {
            for (id in ids) {
                runCatching { syncNotebookToCustomFolder(id) }
            }
        }
    }

    /** Moves a folder (and all its nested subfolders & active notebooks) to Trash for 30 days. */
    @Synchronized
    fun deleteFolder(folderId: String) {
        val now = System.currentTimeMillis()
        val subtreeIds = FolderTreeHelper.collectSubtreeFolderIds(folderId, listFolders())
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (fId in subtreeIds) {
                db.update(
                    "folders",
                    ContentValues().apply { put("deleted_at", now) },
                    "id = ?",
                    arrayOf(fId),
                )
                db.update(
                    "notebooks",
                    ContentValues().apply { put("deleted_at", now) },
                    "folder_id = ? AND deleted_at = 0",
                    arrayOf(fId),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun restoreFolder(folderId: String) {
        val allIncludingTrashed = listAllFoldersIncludingTrashed()
        val target = allIncludingTrashed.firstOrNull { it.id == folderId }
        val parentIsTrashed = target?.parentId?.let { pId ->
            allIncludingTrashed.firstOrNull { it.id == pId }?.deletedAt?.let { it > 0L } ?: true
        } ?: false
        val subtreeIds = FolderTreeHelper.collectSubtreeFolderIds(folderId, allIncludingTrashed)

        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (fId in subtreeIds) {
                val cv = ContentValues().apply {
                    put("deleted_at", 0L)
                    if (fId == folderId && parentIsTrashed) {
                        putNull("parent_id")
                    }
                }
                db.update("folders", cv, "id = ?", arrayOf(fId))
                db.update(
                    "notebooks",
                    ContentValues().apply { put("deleted_at", 0L) },
                    "folder_id = ? AND deleted_at > 0",
                    arrayOf(fId),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun permanentlyDeleteFolder(folderId: String) {
        val subtreeIds = FolderTreeHelper.collectSubtreeFolderIds(folderId, listAllFoldersIncludingTrashed())
        val childNbIds = mutableListOf<String>()
        for (fId in subtreeIds) {
            dbHelper.readableDatabase.rawQuery(
                "SELECT id FROM notebooks WHERE folder_id = ?",
                arrayOf(fId),
            ).use { c ->
                while (c.moveToNext()) childNbIds += c.getString(0)
            }
        }
        childNbIds.forEach { permanentlyDeleteNotebook(it) }
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (fId in subtreeIds) {
                db.delete("folders", "id = ?", arrayOf(fId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    private fun listAllFoldersIncludingTrashed(): List<FolderRecord> {
        val out = mutableListOf<FolderRecord>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT id, name, created_at, deleted_at, parent_id FROM folders",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out += FolderRecord(
                    id = c.getString(0),
                    name = c.getString(1),
                    createdAt = c.getLong(2),
                    notebookCount = 0,
                    deletedAt = c.getLong(3),
                    parentId = if (c.isNull(4)) null else c.getString(4),
                )
            }
        }
        return out
    }

    @Synchronized
    fun listNotebooks(folderId: String?): List<NotebookRecord> {
        val sql = if (folderId == null) {
            """
            SELECT n.id, n.folder_id, n.title, n.default_template, n.created_at, n.updated_at,
                   (SELECT COUNT(*) FROM pages p WHERE p.notebook_id = n.id) AS page_count,
                   n.pdf_path,
                   n.scroll_mode
            FROM notebooks n
            WHERE n.deleted_at = 0
            ORDER BY n.updated_at DESC
            """.trimIndent()
        } else {
            """
            SELECT n.id, n.folder_id, n.title, n.default_template, n.created_at, n.updated_at,
                   (SELECT COUNT(*) FROM pages p WHERE p.notebook_id = n.id) AS page_count,
                   n.pdf_path,
                   n.scroll_mode
            FROM notebooks n
            WHERE n.folder_id = ? AND n.deleted_at = 0
            ORDER BY n.updated_at DESC
            """.trimIndent()
        }
        val args = if (folderId == null) null else arrayOf(folderId)
        val out = mutableListOf<NotebookRecord>()
        dbHelper.readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val rawTpl = c.getString(3)
                out += NotebookRecord(
                    id = c.getString(0),
                    folderId = if (c.isNull(1)) null else c.getString(1),
                    title = c.getString(2),
                    defaultTemplate = PageTemplate.fromId(rawTpl),
                    createdAt = c.getLong(4),
                    updatedAt = c.getLong(5),
                    pageCount = c.getInt(6).coerceAtLeast(1),
                    pdfPath = if (c.isNull(7)) null else c.getString(7),
                    scrollMode = NotebookScrollMode.fromId(if (c.isNull(8)) null else c.getString(8)),
                    deletedAt = 0L,
                    defaultCustomTemplateId = CustomTemplateStore.parseCustomTemplateId(rawTpl),
                )
            }
        }
        return out
    }

    @Synchronized
    fun listTrashedNotebooks(): List<NotebookRecord> {
        val out = mutableListOf<NotebookRecord>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT n.id, n.folder_id, n.title, n.default_template, n.created_at, n.updated_at,
                   (SELECT COUNT(*) FROM pages p WHERE p.notebook_id = n.id) AS page_count,
                   n.pdf_path,
                   n.scroll_mode,
                   n.deleted_at
            FROM notebooks n
            WHERE n.deleted_at > 0
            ORDER BY n.deleted_at DESC
            """.trimIndent(),
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val rawTpl = c.getString(3)
                out += NotebookRecord(
                    id = c.getString(0),
                    folderId = if (c.isNull(1)) null else c.getString(1),
                    title = c.getString(2),
                    defaultTemplate = PageTemplate.fromId(rawTpl),
                    createdAt = c.getLong(4),
                    updatedAt = c.getLong(5),
                    pageCount = c.getInt(6).coerceAtLeast(1),
                    pdfPath = if (c.isNull(7)) null else c.getString(7),
                    scrollMode = NotebookScrollMode.fromId(if (c.isNull(8)) null else c.getString(8)),
                    deletedAt = c.getLong(9),
                    defaultCustomTemplateId = CustomTemplateStore.parseCustomTemplateId(rawTpl),
                )
            }
        }
        return out
    }

    @Synchronized
    fun countTrashedItems(): Int {
        var total = 0
        dbHelper.readableDatabase.rawQuery("SELECT COUNT(*) FROM notebooks WHERE deleted_at > 0", null).use { c ->
            if (c.moveToFirst()) total += c.getInt(0)
        }
        dbHelper.readableDatabase.rawQuery("SELECT COUNT(*) FROM folders WHERE deleted_at > 0", null).use { c ->
            if (c.moveToFirst()) total += c.getInt(0)
        }
        return total
    }

    @Synchronized
    fun listPdfNotebooks(): List<NotebookRecord> {
        return listNotebooks(null).filter { it.isPdfNotebook }
    }

    @Synchronized
    fun getNotebook(notebookId: String): NotebookRecord? {
        val sql = """
            SELECT n.id, n.folder_id, n.title, n.default_template, n.created_at, n.updated_at,
                   (SELECT COUNT(*) FROM pages p WHERE p.notebook_id = n.id) AS page_count,
                   n.pdf_path,
                   n.scroll_mode
            FROM notebooks n
            WHERE n.id = ?
        """.trimIndent()
        dbHelper.readableDatabase.rawQuery(sql, arrayOf(notebookId)).use { c ->
            if (!c.moveToFirst()) return null
            val rawTpl = c.getString(3)
            return NotebookRecord(
                id = c.getString(0),
                folderId = if (c.isNull(1)) null else c.getString(1),
                title = c.getString(2),
                defaultTemplate = PageTemplate.fromId(rawTpl),
                createdAt = c.getLong(4),
                updatedAt = c.getLong(5),
                pageCount = c.getInt(6).coerceAtLeast(1),
                pdfPath = if (c.isNull(7)) null else c.getString(7),
                scrollMode = NotebookScrollMode.fromId(if (c.isNull(8)) null else c.getString(8)),
                defaultCustomTemplateId = CustomTemplateStore.parseCustomTemplateId(rawTpl),
            )
        }
    }

    @Synchronized
    fun createNotebook(
        title: String,
        folderId: String?,
        template: PageTemplate,
        scrollMode: NotebookScrollMode = NotebookScrollMode.PAGED,
        customTemplateId: String? = null,
    ): NotebookRecord {
        val trimmed = title.trim().ifEmpty { "Untitled Notebook" }
        val now = System.currentTimeMillis()
        val nbId = UUID.randomUUID().toString()
        val pageId = UUID.randomUUID().toString()
        val tplRef = CustomTemplateStore.toTemplateRef(template, customTemplateId)
        val initialPageCount = if (scrollMode == NotebookScrollMode.CONTINUOUS) 2 else 1
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("notebooks", null, ContentValues().apply {
                put("id", nbId)
                if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
                put("title", trimmed)
                put("default_template", tplRef)
                putNull("pdf_path")
                put("scroll_mode", scrollMode.id)
                put("created_at", now)
                put("updated_at", now)
            })
            for (idx in 0 until initialPageCount) {
                db.insertOrThrow("pages", null, ContentValues().apply {
                    put("id", if (idx == 0) pageId else UUID.randomUUID().toString())
                    put("notebook_id", nbId)
                    put("page_index", idx)
                    put("template", tplRef)
                    put("pdf_page_index", -1)
                    put("width_px", 0)
                    put("height_px", 0)
                    put("shapes_blob", ByteArray(0))
                    put("updated_at", now)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(nbId)
        return NotebookRecord(nbId, folderId, trimmed, template, now, now, initialPageCount, null, scrollMode, 0L, customTemplateId)
    }

    @Synchronized
    fun updateNotebookScrollMode(notebookId: String, scrollMode: NotebookScrollMode) {
        dbHelper.writableDatabase.update(
            "notebooks",
            ContentValues().apply {
                put("scroll_mode", scrollMode.id)
                put("updated_at", System.currentTimeMillis())
            },
            "id = ?",
            arrayOf(notebookId),
        )
    }

    /**
     * Imports a PDF from Uri or local File into private storage and creates a multi-page PDF notebook.
     */
    @Synchronized
    fun importPdfNotebook(
        sourceUri: Uri?,
        sourceFile: File?,
        title: String,
        folderId: String?,
        scrollMode: NotebookScrollMode = NotebookScrollMode.PAGED,
    ): NotebookRecord {
        val nbId = UUID.randomUUID().toString()
        val destFile = File(pdfStorageDir, "$nbId.pdf")
        if (sourceUri != null) {
            appContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(destFile).use { output -> input.copyTo(output) }
            } ?: throw IllegalStateException("Cannot read selected PDF file")
        } else if (sourceFile != null && sourceFile.exists()) {
            sourceFile.copyTo(destFile, overwrite = true)
        } else {
            throw IllegalArgumentException("No PDF source provided")
        }

        val pageCount = PdfPageRenderer.getPageCount(destFile.absolutePath).coerceAtLeast(1)
        val trimmed = title.removeSuffix(".pdf").removeSuffix(".PDF").trim().ifEmpty { "PDF Document" }
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("notebooks", null, ContentValues().apply {
                put("id", nbId)
                if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
                put("title", trimmed)
                put("default_template", PageTemplate.BLANK.id)
                put("pdf_path", destFile.absolutePath)
                put("scroll_mode", scrollMode.id)
                put("created_at", now)
                put("updated_at", now)
            })
            for (i in 0 until pageCount) {
                db.insertOrThrow("pages", null, ContentValues().apply {
                    put("id", UUID.randomUUID().toString())
                    put("notebook_id", nbId)
                    put("page_index", i)
                    put("template", PageTemplate.BLANK.id)
                    put("pdf_page_index", i)
                    put("width_px", 0)
                    put("height_px", 0)
                    put("shapes_blob", ByteArray(0))
                    put("updated_at", now)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(nbId)
        return NotebookRecord(nbId, folderId, trimmed, PageTemplate.BLANK, now, now, pageCount, destFile.absolutePath, scrollMode)
    }

    /**
     * Persists a notebook parsed from a Boox `.note` file directly into SQLite.
     */
    @Synchronized
    fun createNotebookWithPages(
        title: String,
        folderId: String?,
        template: PageTemplate,
        pagesShapes: List<Pair<List<Shape>, Pair<Int, Int>>>,
    ): NotebookRecord {
        val trimmed = title.trim().ifEmpty { "Boox Note" }
        val now = System.currentTimeMillis()
        val nbId = UUID.randomUUID().toString()
        val effectivePages = if (pagesShapes.isEmpty()) {
            listOf(emptyList<Shape>() to (0 to 0))
        } else {
            pagesShapes
        }
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("notebooks", null, ContentValues().apply {
                put("id", nbId)
                if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
                put("title", trimmed)
                put("default_template", template.id)
                putNull("pdf_path")
                put("created_at", now)
                put("updated_at", now)
            })
            effectivePages.forEachIndexed { idx, (shapes, dims) ->
                db.insertOrThrow("pages", null, ContentValues().apply {
                    put("id", UUID.randomUUID().toString())
                    put("notebook_id", nbId)
                    put("page_index", idx)
                    put("template", template.id)
                    put("pdf_page_index", -1)
                    put("width_px", dims.first)
                    put("height_px", dims.second)
                    put("shapes_blob", ShapeCodec.encodeShapes(shapes))
                    put("updated_at", now)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(nbId)
        return NotebookRecord(nbId, folderId, trimmed, template, now, now, effectivePages.size, null)
    }

    /**
     * Persists a parsed Boox `.note` notebook including per-page templates, exact A4 dimensions,
     * vector shapes, and embedded PNG/JPEG images in a single atomic transaction.
     */
    @Synchronized
    fun createNotebookFromBooxImport(
        parsed: BooxNoteImporter.ParsedBooxNotebook,
        folderId: String?,
    ): NotebookRecord {
        val trimmed = parsed.title.trim().ifEmpty { "Boox Note" }
        val now = System.currentTimeMillis()
        val nbId = UUID.randomUUID().toString()
        val defaultTpl = parsed.defaultTemplate
        val effectivePages = if (parsed.pages.isEmpty()) {
            listOf(
                BooxNoteImporter.ParsedBooxPage(
                    pageId = "page-1",
                    width = parsed.canvasWidth,
                    height = parsed.canvasHeight,
                    shapes = emptyList(),
                    images = emptyList(),
                    template = defaultTpl,
                ),
            )
        } else {
            parsed.pages
        }

        // Write image files ahead of transaction; clean up on rollback
        val savedImageFiles = mutableListOf<File>()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("notebooks", null, ContentValues().apply {
                put("id", nbId)
                if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
                put("title", trimmed)
                put("default_template", defaultTpl.id)
                putNull("pdf_path")
                put("created_at", now)
                put("updated_at", now)
            })
            effectivePages.forEachIndexed { idx, page ->
                val pageId = UUID.randomUUID().toString()
                db.insertOrThrow("pages", null, ContentValues().apply {
                    put("id", pageId)
                    put("notebook_id", nbId)
                    put("page_index", idx)
                    put("template", page.template.id)
                    put("pdf_page_index", -1)
                    put("width_px", page.width)
                    put("height_px", page.height)
                    put("shapes_blob", ShapeCodec.encodeShapes(page.shapes))
                    put("updated_at", now)
                })
                for (img in page.images) {
                    if (img.bytes.isEmpty()) continue
                    val ext = img.fileExtension.ifBlank { "png" }
                    val imgId = UUID.randomUUID().toString()
                    val destFile = File(imageStorageDir, "$imgId.$ext")
                    FileOutputStream(destFile).use { fos ->
                        fos.write(img.bytes)
                    }
                    savedImageFiles += destFile
                    db.insertOrThrow("page_images", null, ContentValues().apply {
                        put("id", imgId)
                        put("page_id", pageId)
                        put("file_path", destFile.absolutePath)
                        put("x", img.x)
                        put("y", img.y)
                        put("width", img.width)
                        put("height", img.height)
                        put("z_order", img.zOrder)
                    })
                }
            }
            db.setTransactionSuccessful()
        } catch (t: Throwable) {
            for (f in savedImageFiles) runCatching { f.delete() }
            throw t
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(nbId)
        return NotebookRecord(nbId, folderId, trimmed, defaultTpl, now, now, effectivePages.size, null)
    }

    /**
     * Begins a constant-RAM streaming Boox `.note` import by creating the notebook row upfront.
     * Follow with [appendStreamingBooxPage] for each page and finish with [finishStreamingBooxNotebook]
     * (or clean up via [abortStreamingBooxNotebook] on failure).
     */
    @Synchronized
    fun beginStreamingBooxNotebook(
        title: String,
        folderId: String?,
        defaultTemplate: PageTemplate,
    ): String {
        val trimmed = title.trim().ifEmpty { "Boox Note" }
        val now = System.currentTimeMillis()
        val nbId = UUID.randomUUID().toString()
        dbHelper.writableDatabase.insertOrThrow("notebooks", null, ContentValues().apply {
            put("id", nbId)
            if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
            put("title", trimmed)
            put("default_template", defaultTemplate.id)
            putNull("pdf_path")
            put("created_at", now)
            put("updated_at", now)
        })
        return nbId
    }

    /**
     * Encodes and persists a single streamed Boox page (+ its embedded images) immediately to SQLite
     * so all TouchPoint objects from this page can be garbage-collected before parsing the next page.
     */
    @Synchronized
    fun appendStreamingBooxPage(
        notebookId: String,
        pageIndex: Int,
        page: BooxNoteImporter.ParsedBooxPage,
    ) {
        val now = System.currentTimeMillis()
        val pageId = UUID.randomUUID().toString()
        val encodedShapes = ShapeCodec.encodeShapes(page.shapes)
        val savedImageFiles = mutableListOf<File>()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("pages", null, ContentValues().apply {
                put("id", pageId)
                put("notebook_id", notebookId)
                put("page_index", pageIndex)
                put("template", page.template.id)
                put("pdf_page_index", -1)
                put("width_px", page.width)
                put("height_px", page.height)
                put("shapes_blob", encodedShapes)
                put("updated_at", now)
            })
            for (img in page.images) {
                if (img.bytes.isEmpty()) continue
                val ext = img.fileExtension.ifBlank { "png" }
                val imgId = UUID.randomUUID().toString()
                val destFile = File(imageStorageDir, "$imgId.$ext")
                FileOutputStream(destFile).use { fos -> fos.write(img.bytes) }
                savedImageFiles += destFile
                db.insertOrThrow("page_images", null, ContentValues().apply {
                    put("id", imgId)
                    put("page_id", pageId)
                    put("file_path", destFile.absolutePath)
                    put("x", img.x)
                    put("y", img.y)
                    put("width", img.width)
                    put("height", img.height)
                    put("z_order", img.zOrder)
                })
            }
            db.setTransactionSuccessful()
        } catch (t: Throwable) {
            for (f in savedImageFiles) runCatching { f.delete() }
            throw t
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun finishStreamingBooxNotebook(
        notebookId: String,
        folderId: String?,
        title: String,
        defaultTemplate: PageTemplate,
        pageCount: Int,
    ): NotebookRecord {
        val trimmed = title.trim().ifEmpty { "Boox Note" }
        val now = System.currentTimeMillis()
        dbHelper.writableDatabase.update(
            "notebooks",
            ContentValues().apply { put("updated_at", now) },
            "id = ?",
            arrayOf(notebookId),
        )
        syncNotebookToCustomFolderAsync(notebookId)
        return NotebookRecord(notebookId, folderId, trimmed, defaultTemplate, now, now, pageCount.coerceAtLeast(1), null)
    }

    @Synchronized
    fun abortStreamingBooxNotebook(notebookId: String) {
        runCatching { permanentlyDeleteNotebook(notebookId) }
    }

    @Synchronized
    fun renameNotebook(notebookId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        dbHelper.writableDatabase.update(
            "notebooks",
            ContentValues().apply {
                put("title", trimmed)
                put("updated_at", System.currentTimeMillis())
            },
            "id = ?",
            arrayOf(notebookId),
        )
        syncNotebookToCustomFolderAsync(notebookId)
    }

    @Synchronized
    fun moveNotebookToFolder(notebookId: String, folderId: String?) {
        dbHelper.writableDatabase.update(
            "notebooks",
            ContentValues().apply {
                if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
                put("updated_at", System.currentTimeMillis())
            },
            "id = ?",
            arrayOf(notebookId),
        )
        syncNotebookToCustomFolderAsync(notebookId)
    }

    /** Moves a notebook to Trash (soft-delete, retained for 30 days). */
    @Synchronized
    fun deleteNotebook(notebookId: String) {
        dbHelper.writableDatabase.update(
            "notebooks",
            ContentValues().apply { put("deleted_at", System.currentTimeMillis()) },
            "id = ?",
            arrayOf(notebookId),
        )
    }

    /** Moves multiple notebooks to [folderId] (or Library root when null) in one atomic transaction. */
    @Synchronized
    fun moveNotebooksToFolder(notebookIds: List<String>, folderId: String?): Int {
        if (notebookIds.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        var moved = 0
        db.beginTransaction()
        try {
            for (id in notebookIds) {
                moved += db.update(
                    "notebooks",
                    ContentValues().apply {
                        if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
                        put("updated_at", now)
                    },
                    "id = ? AND deleted_at = 0",
                    arrayOf(id),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        for (id in notebookIds) {
            syncNotebookToCustomFolderAsync(id)
        }
        return moved
    }

    /** Soft-deletes multiple notebooks to Trash (30-day recovery) in one atomic transaction. */
    @Synchronized
    fun deleteNotebooks(notebookIds: List<String>): Int {
        if (notebookIds.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        var deleted = 0
        db.beginTransaction()
        try {
            for (id in notebookIds) {
                deleted += db.update(
                    "notebooks",
                    ContentValues().apply { put("deleted_at", now) },
                    "id = ? AND deleted_at = 0",
                    arrayOf(id),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return deleted
    }

    /** Applies [template] (or [customTemplateId]) to every non-PDF page & default_template across all [notebookIds]. */
    @Synchronized
    fun updateTemplateForNotebooks(
        notebookIds: List<String>,
        template: PageTemplate,
        customTemplateId: String? = null,
    ): Int {
        if (notebookIds.isEmpty()) return 0
        val tplRef = CustomTemplateStore.toTemplateRef(template, customTemplateId)
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        var updatedPages = 0
        db.beginTransaction()
        try {
            for (nbId in notebookIds) {
                updatedPages += db.update(
                    "pages",
                    ContentValues().apply {
                        put("template", tplRef)
                        put("updated_at", now)
                    },
                    "notebook_id = ? AND pdf_page_index < 0",
                    arrayOf(nbId),
                )
                db.update(
                    "notebooks",
                    ContentValues().apply {
                        put("default_template", tplRef)
                        put("updated_at", now)
                    },
                    "id = ?",
                    arrayOf(nbId),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        for (nbId in notebookIds) {
            syncNotebookToCustomFolderAsync(nbId)
        }
        return updatedPages
    }

    /** Updates the page flow ([NotebookScrollMode]) across all [notebookIds]. */
    @Synchronized
    fun updateScrollModeForNotebooks(notebookIds: List<String>, scrollMode: NotebookScrollMode): Int {
        if (notebookIds.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        var updated = 0
        db.beginTransaction()
        try {
            for (nbId in notebookIds) {
                updated += db.update(
                    "notebooks",
                    ContentValues().apply {
                        put("scroll_mode", scrollMode.id)
                        put("updated_at", now)
                    },
                    "id = ?",
                    arrayOf(nbId),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return updated
    }

    /**
     * Deep-copies a notebook (all pages, strokes, independent image files, and optional PDF)
     * as "<Title> (Copy)" inside the same folder.
     */
    @Synchronized
    fun duplicateNotebook(notebookId: String): NotebookRecord? {
        val src = getNotebook(notebookId) ?: return null
        val srcPages = listPages(notebookId)
        val now = System.currentTimeMillis()
        val newNbId = UUID.randomUUID().toString()
        val newTitle = "${src.title} (Copy)"
        val copiedFiles = mutableListOf<File>()
        val newPdfPath = src.pdfPath?.let { p ->
            val srcPdf = File(p)
            if (srcPdf.exists()) {
                val destPdf = File(pdfStorageDir, "$newNbId.pdf")
                srcPdf.copyTo(destPdf, overwrite = true)
                copiedFiles += destPdf
                destPdf.absolutePath
            } else {
                null
            }
        }
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("notebooks", null, ContentValues().apply {
                put("id", newNbId)
                if (src.folderId != null) put("folder_id", src.folderId) else putNull("folder_id")
                put("title", newTitle)
                put("default_template", src.defaultTemplateRef)
                if (newPdfPath != null) put("pdf_path", newPdfPath) else putNull("pdf_path")
                put("scroll_mode", src.scrollMode.id)
                put("created_at", now)
                put("updated_at", now)
            })
            for ((idx, p) in srcPages.withIndex()) {
                val newPageId = UUID.randomUUID().toString()
                val rawBlob = loadRawShapesBlob(p.id)
                db.insertOrThrow("pages", null, ContentValues().apply {
                    put("id", newPageId)
                    put("notebook_id", newNbId)
                    put("page_index", idx)
                    put("template", p.templateRef)
                    put("pdf_page_index", if (newPdfPath != null) p.pdfPageIndex else -1)
                    put("width_px", p.widthPx)
                    put("height_px", p.heightPx)
                    put("shapes_blob", rawBlob)
                    put("updated_at", now)
                    put("title", p.title)
                    put("bookmarked", if (p.isBookmarked) 1 else 0)
                })
                for (img in listPageImages(p.id)) {
                    val srcImg = File(img.filePath)
                    if (!srcImg.exists()) continue
                    val newImgId = UUID.randomUUID().toString()
                    val ext = srcImg.extension.ifBlank { "png" }
                    val destImg = File(imageStorageDir, "$newImgId.$ext")
                    srcImg.copyTo(destImg, overwrite = true)
                    copiedFiles += destImg
                    db.insertOrThrow("page_images", null, ContentValues().apply {
                        put("id", newImgId)
                        put("page_id", newPageId)
                        put("file_path", destImg.absolutePath)
                        put("x", img.x)
                        put("y", img.y)
                        put("width", img.width)
                        put("height", img.height)
                        put("z_order", img.zOrder)
                        put("locked", if (img.locked) 1 else 0)
                    })
                }
                for (h in listPageHeadings(p.id)) {
                    val newHeadingId = UUID.randomUUID().toString()
                    val copiedPreviewPath = h.previewPath?.let { path ->
                        val srcPrev = File(path)
                        if (srcPrev.exists()) {
                            val destPrev = File(imageStorageDir, "heading_$newHeadingId.png")
                            srcPrev.copyTo(destPrev, overwrite = true)
                            copiedFiles += destPrev
                            destPrev.absolutePath
                        } else {
                            null
                        }
                    }
                    db.insertOrThrow("page_headings", null, ContentValues().apply {
                        put("id", newHeadingId)
                        put("notebook_id", newNbId)
                        put("page_id", newPageId)
                        put("title", h.title)
                        put("anchor_y", h.anchorY)
                        if (copiedPreviewPath != null) put("preview_path", copiedPreviewPath) else putNull("preview_path")
                        put("created_at", now)
                    })
                }
            }
            db.setTransactionSuccessful()
        } catch (t: Throwable) {
            for (f in copiedFiles) runCatching { f.delete() }
            throw t
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(newNbId)
        return NotebookRecord(
            id = newNbId,
            folderId = src.folderId,
            title = newTitle,
            defaultTemplate = src.defaultTemplate,
            createdAt = now,
            updatedAt = now,
            pageCount = srcPages.size,
            pdfPath = newPdfPath,
            scrollMode = src.scrollMode,
            defaultCustomTemplateId = src.defaultCustomTemplateId,
        )
    }

    /**
     * Merges [orderedSourceIds] sequentially into one new notebook, preserving every page's strokes,
     * templates, embedded images (copied independently so deleting originals is 100% safe), and PDF
     * backgrounds (single PDF copied verbatim; multiple distinct PDFs concatenated cleanly).
     * Streams page-by-page so even merging huge 150-page notebooks keeps constant low RAM.
     */
    @Synchronized
    fun mergeNotebooks(
        orderedSourceIds: List<String>,
        mergedTitle: String,
        targetFolderId: String?,
        moveOriginalsToTrash: Boolean = false,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): NotebookRecord {
        val sources = orderedSourceIds.mapNotNull { getNotebook(it) }
        require(sources.size >= 2) { "Select at least 2 notebooks to merge" }

        val pagesBySource = sources.map { src -> src to listPages(src.id) }
        val totalPages = pagesBySource.sumOf { it.second.size }.coerceAtLeast(1)

        val now = System.currentTimeMillis()
        val mergedId = UUID.randomUUID().toString()
        val trimmedTitle = mergedTitle.trim().ifEmpty { "${sources.first().title} (Merged)" }
        val primaryNb = sources.firstOrNull { !it.isPdfNotebook } ?: sources.first()
        val primaryTemplate = primaryNb.defaultTemplate
        val primaryCustomTemplateId = primaryNb.defaultCustomTemplateId
        val primaryTemplateRef = primaryNb.defaultTemplateRef
        val primaryScrollMode = sources.first().scrollMode

        // Resolve PDF backgrounds across sources cleanly
        val referencedPdfSources = mutableListOf<Pair<String, Int>>()
        val distinctPdfPaths = LinkedHashSet<String>()
        for ((src, srcPages) in pagesBySource) {
            val pdfPath = src.pdfPath?.takeIf { File(it).exists() } ?: continue
            for (p in srcPages) {
                if (p.pdfPageIndex >= 0) {
                    distinctPdfPaths += pdfPath
                    referencedPdfSources += pdfPath to p.pdfPageIndex
                }
            }
        }

        val copiedFiles = mutableListOf<File>()
        val mergedPdfPath: String? = when (distinctPdfPaths.size) {
            0 -> null
            1 -> {
                val srcPdf = File(distinctPdfPaths.first())
                val destPdf = File(pdfStorageDir, "$mergedId.pdf")
                srcPdf.copyTo(destPdf, overwrite = true)
                copiedFiles += destPdf
                destPdf.absolutePath
            }
            else -> {
                val destPdf = File(pdfStorageDir, "$mergedId.pdf")
                PdfPageRenderer.mergePdfPagesToFile(referencedPdfSources, destPdf)
                copiedFiles += destPdf
                destPdf.absolutePath
            }
        }
        val remapPdfIndices = distinctPdfPaths.size >= 2

        val db = dbHelper.writableDatabase
        var outPageIdx = 0
        var nextRemappedPdfIdx = 0
        db.beginTransaction()
        try {
            db.insertOrThrow("notebooks", null, ContentValues().apply {
                put("id", mergedId)
                if (targetFolderId != null) put("folder_id", targetFolderId) else putNull("folder_id")
                put("title", trimmedTitle)
                put("default_template", primaryTemplateRef)
                if (mergedPdfPath != null) put("pdf_path", mergedPdfPath) else putNull("pdf_path")
                put("scroll_mode", primaryScrollMode.id)
                put("created_at", now)
                put("updated_at", now)
            })

            for ((src, srcPages) in pagesBySource) {
                val srcHasPdf = src.pdfPath != null && File(src.pdfPath).exists()
                for (p in srcPages) {
                    val newPageId = UUID.randomUUID().toString()
                    val rawBlob = loadRawShapesBlob(p.id)
                    val outPdfPageIndex = when {
                        mergedPdfPath == null || !srcHasPdf || p.pdfPageIndex < 0 -> -1
                        remapPdfIndices -> nextRemappedPdfIdx++
                        else -> p.pdfPageIndex
                    }
                    db.insertOrThrow("pages", null, ContentValues().apply {
                        put("id", newPageId)
                        put("notebook_id", mergedId)
                        put("page_index", outPageIdx)
                        put("template", p.templateRef)
                        put("pdf_page_index", outPdfPageIndex)
                        put("width_px", p.widthPx)
                        put("height_px", p.heightPx)
                        put("shapes_blob", rawBlob)
                        put("updated_at", now)
                        put("title", p.title)
                        put("bookmarked", if (p.isBookmarked) 1 else 0)
                    })
                    for (img in listPageImages(p.id)) {
                        val srcImg = File(img.filePath)
                        if (!srcImg.exists()) continue
                        val newImgId = UUID.randomUUID().toString()
                        val ext = srcImg.extension.ifBlank { "png" }
                        val destImg = File(imageStorageDir, "$newImgId.$ext")
                        srcImg.copyTo(destImg, overwrite = true)
                        copiedFiles += destImg
                        db.insertOrThrow("page_images", null, ContentValues().apply {
                            put("id", newImgId)
                            put("page_id", newPageId)
                            put("file_path", destImg.absolutePath)
                            put("x", img.x)
                            put("y", img.y)
                            put("width", img.width)
                            put("height", img.height)
                            put("z_order", img.zOrder)
                            put("locked", if (img.locked) 1 else 0)
                        })
                    }
                    for (h in listPageHeadings(p.id)) {
                        val newHeadingId = UUID.randomUUID().toString()
                        val copiedPreviewPath = h.previewPath?.let { path ->
                            val srcPrev = File(path)
                            if (srcPrev.exists()) {
                                val destPrev = File(imageStorageDir, "heading_$newHeadingId.png")
                                srcPrev.copyTo(destPrev, overwrite = true)
                                copiedFiles += destPrev
                                destPrev.absolutePath
                            } else {
                                null
                            }
                        }
                        db.insertOrThrow("page_headings", null, ContentValues().apply {
                            put("id", newHeadingId)
                            put("notebook_id", mergedId)
                            put("page_id", newPageId)
                            put("title", h.title)
                            put("anchor_y", h.anchorY)
                            if (copiedPreviewPath != null) put("preview_path", copiedPreviewPath) else putNull("preview_path")
                            put("created_at", now)
                        })
                    }
                    outPageIdx++
                    onProgress?.invoke(outPageIdx, totalPages)
                }
            }

            if (outPageIdx == 0) {
                db.insertOrThrow("pages", null, ContentValues().apply {
                    put("id", UUID.randomUUID().toString())
                    put("notebook_id", mergedId)
                    put("page_index", 0)
                    put("template", primaryTemplateRef)
                    put("pdf_page_index", -1)
                    put("width_px", 0)
                    put("height_px", 0)
                    put("shapes_blob", ByteArray(0))
                    put("updated_at", now)
                })
                outPageIdx = 1
            }

            if (moveOriginalsToTrash) {
                for (src in sources) {
                    db.update(
                        "notebooks",
                        ContentValues().apply { put("deleted_at", now) },
                        "id = ?",
                        arrayOf(src.id),
                    )
                }
            }

            db.setTransactionSuccessful()
        } catch (t: Throwable) {
            for (f in copiedFiles) runCatching { f.delete() }
            throw t
        } finally {
            db.endTransaction()
        }

        syncNotebookToCustomFolderAsync(mergedId)
        return NotebookRecord(
            id = mergedId,
            folderId = targetFolderId,
            title = trimmedTitle,
            defaultTemplate = primaryTemplate,
            createdAt = now,
            updatedAt = now,
            pageCount = outPageIdx,
            pdfPath = mergedPdfPath,
            scrollMode = primaryScrollMode,
            defaultCustomTemplateId = primaryCustomTemplateId,
        )
    }

    @Synchronized
    fun restoreNotebook(notebookId: String) {
        val nb = getNotebook(notebookId)
        // If parent folder is still trashed, restore notebook cleanly to Library root
        val parentFolderTrashed = nb?.folderId?.let { fId ->
            var trashed = false
            dbHelper.readableDatabase.rawQuery(
                "SELECT deleted_at FROM folders WHERE id = ?",
                arrayOf(fId),
            ).use { c ->
                if (c.moveToFirst()) trashed = c.getLong(0) > 0L
            }
            trashed
        } ?: false
        dbHelper.writableDatabase.update(
            "notebooks",
            ContentValues().apply {
                put("deleted_at", 0L)
                if (parentFolderTrashed) putNull("folder_id")
            },
            "id = ?",
            arrayOf(notebookId),
        )
    }

    @Synchronized
    fun permanentlyDeleteNotebook(notebookId: String) {
        val nb = getNotebook(notebookId)
        val pages = listPages(notebookId)
        val imagePaths = pages.flatMap { listPageImages(it.id).map { img -> img.filePath } }
        val headingPaths = listNotebookHeadings(notebookId).mapNotNull { it.previewPath }
        dbHelper.writableDatabase.delete("notebooks", "id = ?", arrayOf(notebookId))
        nb?.pdfPath?.let { path ->
            PdfPageRenderer.evictPdf(path)
            runCatching { File(path).delete() }
        }
        imagePaths.forEach { path -> runCatching { File(path).delete() } }
        headingPaths.forEach { path -> runCatching { File(path).delete() } }
        NotebookHistoryStore.deleteNotebookHistory(appContext, notebookId)
        deleteNotebookFromCustomFolderAsync(notebookId)
    }

    @Synchronized
    fun emptyTrash(): Int {
        val trashedNbs = listTrashedNotebooks()
        val trashedFolders = listTrashedFolders()
        trashedNbs.forEach { permanentlyDeleteNotebook(it.id) }
        trashedFolders.forEach { dbHelper.writableDatabase.delete("folders", "id = ?", arrayOf(it.id)) }
        return trashedNbs.size + trashedFolders.size
    }

    @Synchronized
    fun purgeExpiredTrash(nowMs: Long = System.currentTimeMillis()): Int {
        val cutoff = nowMs - TRASH_RETENTION_MS
        val expiredNbs = mutableListOf<String>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT id FROM notebooks WHERE deleted_at > 0 AND deleted_at <= ?",
            arrayOf(cutoff.toString()),
        ).use { c ->
            while (c.moveToNext()) expiredNbs += c.getString(0)
        }
        expiredNbs.forEach { permanentlyDeleteNotebook(it) }
        val deletedFolders = dbHelper.writableDatabase.delete(
            "folders",
            "deleted_at > 0 AND deleted_at <= ?",
            arrayOf(cutoff.toString()),
        )
        return expiredNbs.size + deletedFolders
    }

    @Synchronized
    fun listPages(notebookId: String): List<PageRecord> {
        val out = mutableListOf<PageRecord>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT id, notebook_id, page_index, template, width_px, height_px, updated_at, pdf_page_index, title, bookmarked
            FROM pages
            WHERE notebook_id = ?
            ORDER BY page_index ASC
            """.trimIndent(),
            arrayOf(notebookId),
        ).use { c ->
            while (c.moveToNext()) {
                val rawTpl = c.getString(3)
                out += PageRecord(
                    id = c.getString(0),
                    notebookId = c.getString(1),
                    pageIndex = c.getInt(2),
                    template = PageTemplate.fromId(rawTpl),
                    widthPx = c.getInt(4),
                    heightPx = c.getInt(5),
                    updatedAt = c.getLong(6),
                    pdfPageIndex = c.getInt(7),
                    title = c.getString(8) ?: "",
                    isBookmarked = c.getInt(9) != 0,
                    customTemplateId = CustomTemplateStore.parseCustomTemplateId(rawTpl),
                )
            }
        }
        return out
    }

    @Synchronized
    fun updatePageTitle(notebookId: String, pageId: String, rawTitle: String): String {
        val clean = PageOutlineHelper.sanitizePageTitle(rawTitle)
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.update(
                "pages",
                ContentValues().apply {
                    put("title", clean)
                    put("updated_at", now)
                },
                "id = ?",
                arrayOf(pageId),
            )
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
        return clean
    }

    @Synchronized
    fun setPageBookmarked(notebookId: String, pageId: String, bookmarked: Boolean) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.update(
                "pages",
                ContentValues().apply {
                    put("bookmarked", if (bookmarked) 1 else 0)
                    put("updated_at", now)
                },
                "id = ?",
                arrayOf(pageId),
            )
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
    }

    // ---- Handwritten Lasso Outline Headings ----

    @Synchronized
    fun listNotebookHeadings(notebookId: String): List<PageHeadingRecord> {
        val out = mutableListOf<PageHeadingRecord>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT id, notebook_id, page_id, title, anchor_y, preview_path, created_at
            FROM page_headings
            WHERE notebook_id = ?
            ORDER BY anchor_y ASC, created_at ASC
            """.trimIndent(),
            arrayOf(notebookId),
        ).use { c ->
            while (c.moveToNext()) {
                out += PageHeadingRecord(
                    id = c.getString(0),
                    notebookId = c.getString(1),
                    pageId = c.getString(2),
                    title = c.getString(3) ?: "",
                    anchorY = c.getFloat(4),
                    previewPath = if (c.isNull(5)) null else c.getString(5),
                    createdAt = c.getLong(6),
                )
            }
        }
        return out
    }

    @Synchronized
    fun listPageHeadings(pageId: String): List<PageHeadingRecord> {
        val out = mutableListOf<PageHeadingRecord>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT id, notebook_id, page_id, title, anchor_y, preview_path, created_at
            FROM page_headings
            WHERE page_id = ?
            ORDER BY anchor_y ASC, created_at ASC
            """.trimIndent(),
            arrayOf(pageId),
        ).use { c ->
            while (c.moveToNext()) {
                out += PageHeadingRecord(
                    id = c.getString(0),
                    notebookId = c.getString(1),
                    pageId = c.getString(2),
                    title = c.getString(3) ?: "",
                    anchorY = c.getFloat(4),
                    previewPath = if (c.isNull(5)) null else c.getString(5),
                    createdAt = c.getLong(6),
                )
            }
        }
        return out
    }

    @Synchronized
    fun addPageHeading(
        notebookId: String,
        pageId: String,
        rawTitle: String,
        anchorY: Float,
        previewBitmap: Bitmap?,
    ): PageHeadingRecord {
        val id = UUID.randomUUID().toString()
        val cleanTitle = PageOutlineHelper.sanitizePageTitle(rawTitle)
        val now = System.currentTimeMillis()
        val previewPath = if (previewBitmap != null && !previewBitmap.isRecycled) {
            val dest = File(imageStorageDir, "heading_$id.png")
            FileOutputStream(dest).use { fos ->
                previewBitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            dest.absolutePath
        } else {
            null
        }
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("page_headings", null, ContentValues().apply {
                put("id", id)
                put("notebook_id", notebookId)
                put("page_id", pageId)
                put("title", cleanTitle)
                put("anchor_y", anchorY.coerceAtLeast(0f))
                if (previewPath != null) put("preview_path", previewPath) else putNull("preview_path")
                put("created_at", now)
            })
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return PageHeadingRecord(id, notebookId, pageId, cleanTitle, anchorY.coerceAtLeast(0f), previewPath, now)
    }

    @Synchronized
    fun updatePageHeadingTitle(notebookId: String, headingId: String, rawTitle: String): String {
        val clean = PageOutlineHelper.sanitizePageTitle(rawTitle)
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.update(
                "page_headings",
                ContentValues().apply { put("title", clean) },
                "id = ?",
                arrayOf(headingId),
            )
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return clean
    }

    @Synchronized
    fun deletePageHeading(notebookId: String, headingId: String) {
        var previewPath: String? = null
        dbHelper.readableDatabase.rawQuery(
            "SELECT preview_path FROM page_headings WHERE id = ?",
            arrayOf(headingId),
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) previewPath = c.getString(0)
        }
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("page_headings", "id = ?", arrayOf(headingId))
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        previewPath?.let { runCatching { File(it).delete() } }
    }

    @Synchronized
    fun addPage(notebookId: String, template: PageTemplate, customTemplateId: String? = null): PageRecord {
        val pages = listPages(notebookId)
        val nextIndex = (pages.maxOfOrNull { it.pageIndex } ?: -1) + 1
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val tplRef = CustomTemplateStore.toTemplateRef(template, customTemplateId)
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("pages", null, ContentValues().apply {
                put("id", id)
                put("notebook_id", notebookId)
                put("page_index", nextIndex)
                put("template", tplRef)
                put("pdf_page_index", -1)
                put("width_px", 0)
                put("height_px", 0)
                put("shapes_blob", ByteArray(0))
                put("updated_at", now)
            })
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
        return PageRecord(id, notebookId, nextIndex, template, 0, 0, now, -1, "", false, customTemplateId)
    }

    @Synchronized
    fun duplicatePage(notebookId: String, sourcePageId: String): PageRecord? {
        val pages = listPages(notebookId)
        val src = pages.firstOrNull { it.id == sourcePageId } ?: return null
        val srcBlob = loadRawShapesBlob(sourcePageId)
        val srcImages = listPageImages(sourcePageId)
        val srcHeadings = listPageHeadings(sourcePageId)
        val nextIndex = (pages.maxOfOrNull { it.pageIndex } ?: -1) + 1
        val now = System.currentTimeMillis()
        val newId = UUID.randomUUID().toString()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("pages", null, ContentValues().apply {
                put("id", newId)
                put("notebook_id", notebookId)
                put("page_index", nextIndex)
                put("template", src.templateRef)
                put("pdf_page_index", src.pdfPageIndex)
                put("width_px", src.widthPx)
                put("height_px", src.heightPx)
                put("shapes_blob", srcBlob)
                put("updated_at", now)
                put("title", src.title)
                put("bookmarked", if (src.isBookmarked) 1 else 0)
            })
            for (img in srcImages) {
                val copyId = UUID.randomUUID().toString()
                val copyFile = File(imageStorageDir, "$copyId.png")
                runCatching { File(img.filePath).copyTo(copyFile, overwrite = true) }
                db.insertOrThrow("page_images", null, ContentValues().apply {
                    put("id", copyId)
                    put("page_id", newId)
                    put("file_path", copyFile.absolutePath)
                    put("x", img.x)
                    put("y", img.y)
                    put("width", img.width)
                    put("height", img.height)
                    put("z_order", img.zOrder)
                    put("locked", if (img.locked) 1 else 0)
                })
            }
            for (h in srcHeadings) {
                val copyHeadingId = UUID.randomUUID().toString()
                val copyPreview = h.previewPath?.let { path ->
                    val srcPrev = File(path)
                    if (srcPrev.exists()) {
                        val destPrev = File(imageStorageDir, "heading_$copyHeadingId.png")
                        runCatching { srcPrev.copyTo(destPrev, overwrite = true) }
                        destPrev.absolutePath
                    } else {
                        null
                    }
                }
                db.insertOrThrow("page_headings", null, ContentValues().apply {
                    put("id", copyHeadingId)
                    put("notebook_id", notebookId)
                    put("page_id", newId)
                    put("title", h.title)
                    put("anchor_y", h.anchorY)
                    if (copyPreview != null) put("preview_path", copyPreview) else putNull("preview_path")
                    put("created_at", now)
                })
            }
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
        return PageRecord(newId, notebookId, nextIndex, src.template, src.widthPx, src.heightPx, now, src.pdfPageIndex, src.title, src.isBookmarked, src.customTemplateId)
    }

    @Synchronized
    fun deletePage(notebookId: String, pageId: String): Boolean {
        val pages = listPages(notebookId)
        if (pages.size <= 1) return false
        val imagePaths = listPageImages(pageId).map { it.filePath }
        val headingPaths = listPageHeadings(pageId).mapNotNull { it.previewPath }
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.delete("pages", "id = ?", arrayOf(pageId))
            val remaining = listPages(notebookId)
            remaining.forEachIndexed { idx, p ->
                if (p.pageIndex != idx) {
                    db.update(
                        "pages",
                        ContentValues().apply { put("page_index", idx) },
                        "id = ?",
                        arrayOf(p.id),
                    )
                }
            }
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        imagePaths.forEach { path -> runCatching { File(path).delete() } }
        headingPaths.forEach { path -> runCatching { File(path).delete() } }
        NotebookHistoryStore.deletePageHistory(appContext, notebookId, pageId)
        syncNotebookToCustomFolderAsync(notebookId)
        return true
    }

    @Synchronized
    fun insertPageAt(
        notebookId: String,
        insertIndex: Int,
        template: PageTemplate,
        customTemplateId: String? = null,
    ): PageRecord {
        val existing = listPages(notebookId)
        val clampedIndex = insertIndex.coerceIn(0, existing.size)
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val tplRef = CustomTemplateStore.toTemplateRef(template, customTemplateId)
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (i in existing.size - 1 downTo clampedIndex) {
                db.update(
                    "pages",
                    ContentValues().apply { put("page_index", i + 1) },
                    "id = ?",
                    arrayOf(existing[i].id),
                )
            }
            db.insertOrThrow("pages", null, ContentValues().apply {
                put("id", id)
                put("notebook_id", notebookId)
                put("page_index", clampedIndex)
                put("template", tplRef)
                put("pdf_page_index", -1)
                put("width_px", 0)
                put("height_px", 0)
                put("shapes_blob", ByteArray(0))
                put("updated_at", now)
            })
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
        return PageRecord(id, notebookId, clampedIndex, template, 0, 0, now, -1, "", false, customTemplateId)
    }

    @Synchronized
    fun reorderPages(notebookId: String, orderedPageIds: List<String>) {
        if (orderedPageIds.isEmpty()) return
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            orderedPageIds.forEachIndexed { idx, pageId ->
                db.update(
                    "pages",
                    ContentValues().apply { put("page_index", idx) },
                    "id = ? AND notebook_id = ?",
                    arrayOf(pageId, notebookId),
                )
            }
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
    }

    @Synchronized
    fun deletePages(notebookId: String, pageIds: Set<String>): Int {
        if (pageIds.isEmpty()) return 0
        val allPages = listPages(notebookId)
        if (allPages.size <= 1) return 0
        // Always keep at least one page in the notebook
        val toDelete = allPages.filter { it.id in pageIds }.let { candidates ->
            if (candidates.size >= allPages.size) candidates.dropLast(1) else candidates
        }
        if (toDelete.isEmpty()) return 0
        val imagePaths = toDelete.flatMap { listPageImages(it.id).map { img -> img.filePath } }
        val headingPaths = toDelete.flatMap { listPageHeadings(it.id).mapNotNull { h -> h.previewPath } }
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (p in toDelete) {
                db.delete("pages", "id = ? AND notebook_id = ?", arrayOf(p.id, notebookId))
            }
            val remaining = listPages(notebookId)
            remaining.forEachIndexed { idx, p ->
                if (p.pageIndex != idx) {
                    db.update(
                        "pages",
                        ContentValues().apply { put("page_index", idx) },
                        "id = ?",
                        arrayOf(p.id),
                    )
                }
            }
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        imagePaths.forEach { path -> runCatching { File(path).delete() } }
        headingPaths.forEach { path -> runCatching { File(path).delete() } }
        toDelete.forEach { p -> NotebookHistoryStore.deletePageHistory(appContext, notebookId, p.id) }
        syncNotebookToCustomFolderAsync(notebookId)
        return toDelete.size
    }

    @Synchronized
    fun updatePageTemplate(
        notebookId: String,
        pageId: String,
        template: PageTemplate,
        customTemplateId: String? = null,
    ) {
        val tplRef = CustomTemplateStore.toTemplateRef(template, customTemplateId)
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.update(
                "pages",
                ContentValues().apply {
                    put("template", tplRef)
                    put("updated_at", now)
                },
                "id = ?",
                arrayOf(pageId),
            )
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
    }

    /**
     * Applies [template] (or [customTemplateId]) to every non-PDF page in [notebookId] and updates the notebook's
     * default template for newly created pages in a single atomic SQLite transaction.
     */
    @Synchronized
    fun updateAllPagesTemplate(
        notebookId: String,
        template: PageTemplate,
        customTemplateId: String? = null,
    ): Int {
        val tplRef = CustomTemplateStore.toTemplateRef(template, customTemplateId)
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        var updatedCount = 0
        db.beginTransaction()
        try {
            updatedCount = db.update(
                "pages",
                ContentValues().apply {
                    put("template", tplRef)
                    put("updated_at", now)
                },
                "notebook_id = ? AND pdf_page_index < 0",
                arrayOf(notebookId),
            )
            db.update(
                "notebooks",
                ContentValues().apply {
                    put("default_template", tplRef)
                    put("updated_at", now)
                },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
        return updatedCount
    }

    fun loadPageShapes(pageId: String): List<Shape> {
        return ShapeCodec.decodeShapes(loadRawShapesBlob(pageId))
    }

    @Synchronized
    fun savePageShapes(
        notebookId: String,
        pageId: String,
        shapes: List<Shape>,
        widthPx: Int,
        heightPx: Int,
    ) {
        val blob = ShapeCodec.encodeShapes(shapes)
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.update(
                "pages",
                ContentValues().apply {
                    put("shapes_blob", blob)
                    if (widthPx > 0) put("width_px", widthPx)
                    if (heightPx > 0) put("height_px", heightPx)
                    put("updated_at", now)
                },
                "id = ?",
                arrayOf(pageId),
            )
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
    }

    // ---- Page Images & PDF Snips ----

    @Synchronized
    fun listPageImages(pageId: String): List<PageImage> {
        val out = mutableListOf<PageImage>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT id, page_id, file_path, x, y, width, height, z_order, locked
            FROM page_images
            WHERE page_id = ?
            ORDER BY z_order ASC
            """.trimIndent(),
            arrayOf(pageId),
        ).use { c ->
            while (c.moveToNext()) {
                out += PageImage(
                    id = c.getString(0),
                    pageId = c.getString(1),
                    filePath = c.getString(2),
                    x = c.getFloat(3),
                    y = c.getFloat(4),
                    width = c.getFloat(5),
                    height = c.getFloat(6),
                    zOrder = c.getInt(7),
                    locked = c.getInt(8) != 0,
                )
            }
        }
        return out
    }

    @Synchronized
    fun importImageFromUri(sourceUri: Uri): File {
        val id = UUID.randomUUID().toString()
        val destFile = File(imageStorageDir, "$id.png")
        val decoded = appContext.contentResolver.openInputStream(sourceUri)?.use { stream ->
            BitmapFactory.decodeStream(stream)
        } ?: throw IllegalStateException("Unable to decode image")
        try {
            val maxDim = 2048
            val finalBmp = if (decoded.width > maxDim || decoded.height > maxDim) {
                val scale = maxDim.toFloat() / maxOf(decoded.width, decoded.height)
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }
            FileOutputStream(destFile).use { out ->
                finalBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (finalBmp !== decoded) finalBmp.recycle()
        } finally {
            decoded.recycle()
        }
        return destFile
    }

    @Synchronized
    fun copyImageToStorage(sourceFile: File): File {
        val destFile = File(imageStorageDir, "${UUID.randomUUID()}.png")
        sourceFile.copyTo(destFile, overwrite = true)
        return destFile
    }

    fun saveBitmapToImageStorage(bitmap: android.graphics.Bitmap): File {
        val destFile = File(imageStorageDir, "${UUID.randomUUID()}.png")
        FileOutputStream(destFile).use { fos ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos)
        }
        return destFile
    }

    @Synchronized
    fun upsertPageImage(notebookId: String, image: PageImage) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                "page_images",
                null,
                ContentValues().apply {
                    put("id", image.id)
                    put("page_id", image.pageId)
                    put("file_path", image.filePath)
                    put("x", image.x)
                    put("y", image.y)
                    put("width", image.width)
                    put("height", image.height)
                    put("z_order", image.zOrder)
                    put("locked", if (image.locked) 1 else 0)
                },
                android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        syncNotebookToCustomFolderAsync(notebookId)
    }

    @Synchronized
    fun deletePageImage(notebookId: String, image: PageImage) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("page_images", "id = ?", arrayOf(image.id))
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        runCatching { File(image.filePath).delete() }
        syncNotebookToCustomFolderAsync(notebookId)
    }

    // ---- Study Tape Active-Recall Masking Strips ----

    @Synchronized
    fun listPageTapes(pageId: String): List<StudyTape> {
        val out = mutableListOf<StudyTape>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT id, page_id, x, y, width, height, revealed, created_at
            FROM page_tapes
            WHERE page_id = ?
            ORDER BY created_at ASC
            """.trimIndent(),
            arrayOf(pageId),
        ).use { c ->
            while (c.moveToNext()) {
                out += StudyTape(
                    id = c.getString(0),
                    pageId = c.getString(1),
                    x = c.getFloat(2),
                    y = c.getFloat(3),
                    width = c.getFloat(4),
                    height = c.getFloat(5),
                    revealed = c.getInt(6) != 0,
                    createdAt = c.getLong(7),
                )
            }
        }
        return out
    }

    @Synchronized
    fun upsertPageTape(notebookId: String, tape: StudyTape) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                "page_tapes",
                null,
                ContentValues().apply {
                    put("id", tape.id)
                    put("page_id", tape.pageId)
                    put("x", tape.x)
                    put("y", tape.y)
                    put("width", tape.width)
                    put("height", tape.height)
                    put("revealed", if (tape.revealed) 1 else 0)
                    put("created_at", tape.createdAt)
                },
                android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun deletePageTape(notebookId: String, tapeId: String) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("page_tapes", "id = ?", arrayOf(tapeId))
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun deleteAllPageTapes(notebookId: String, pageId: String) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("page_tapes", "page_id = ?", arrayOf(pageId))
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun setAllPageTapesRevealed(notebookId: String, pageId: String, revealed: Boolean) {
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.update(
                "page_tapes",
                ContentValues().apply { put("revealed", if (revealed) 1 else 0) },
                "page_id = ?",
                arrayOf(pageId),
            )
            db.update(
                "notebooks",
                ContentValues().apply { put("updated_at", now) },
                "id = ?",
                arrayOf(notebookId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- Custom Default Notebook Folder Sync & Restore (SAF) ----

    /**
     * Schedules a coalesced background sync of [notebookId] to the user's Default Notebook Folder.
     * Rapid pen-up saves on large 200-page notebooks are debounced (3.5s) into a single archive write
     * instead of re-zipping the entire notebook after every stroke.
     */
    fun syncNotebookToCustomFolderAsync(notebookId: String, immediate: Boolean = false) {
        if (StorageSettings.getNotebookFolderUri(appContext) == null) return
        pendingSyncTasks.remove(notebookId)?.cancel(false)
        val delayMs = if (immediate) 0L else CUSTOM_FOLDER_SYNC_DEBOUNCE_MS
        val future = syncExecutor.schedule(
            {
                pendingSyncTasks.remove(notebookId)
                runCatching { syncNotebookToCustomFolder(notebookId) }
            },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
        pendingSyncTasks[notebookId] = future
    }

    /**
     * Immediately triggers any debounced custom-folder sync waiting for [notebookId] (called on editor pause).
     */
    fun flushPendingCustomFolderSync(notebookId: String) {
        val pending = pendingSyncTasks.remove(notebookId) ?: return
        pending.cancel(false)
        syncNotebookToCustomFolderAsync(notebookId, immediate = true)
    }

    fun deleteNotebookFromCustomFolderAsync(notebookId: String) {
        pendingSyncTasks.remove(notebookId)?.cancel(false)
        val treeUri = StorageSettings.getNotebookFolderUri(appContext) ?: return
        syncExecutor.execute {
            runCatching {
                StorageSettings.getSyncedNotebookLocation(appContext, notebookId)?.let { (oldFolder, oldFile) ->
                    StorageSettings.deleteFileInSubfolder(appContext, treeUri, oldFolder, oldFile)
                }
                StorageSettings.clearSyncedNotebookLocation(appContext, notebookId)
                StorageSettings.deleteFilesMatchingSuffixesInTree(
                    appContext,
                    treeUri,
                    NotebookArchiveCodec.legacyIdSuffixes(notebookId),
                )
            }
        }
    }

    /**
     * Resolves a clean filename (`<Title>.notesalt`) with no random suffix.
     * Only appends ` (2)`, ` (3)`, ... if another active notebook in the exact same folder
     * shares the identical sanitized base name.
     */
    @Synchronized
    private fun resolveUniqueCleanArchiveName(notebookId: String, title: String, folderId: String?): String {
        val targetBase = NotebookArchiveCodec.cleanArchiveBaseName(title)
        val siblings = if (folderId == null) {
            listNotebooks(null).filter { it.folderId == null }
        } else {
            listNotebooks(folderId)
        }
        val sameNameSiblings = siblings
            .filter { NotebookArchiveCodec.cleanArchiveBaseName(it.title).equals(targetBase, ignoreCase = true) }
            .sortedWith(compareBy<NotebookRecord>({ it.createdAt }, { it.id }))
        val idx = sameNameSiblings.indexOfFirst { it.id == notebookId }
        val dupIndex = if (idx >= 0) idx + 1 else 1
        return NotebookArchiveCodec.archiveFileName(title, dupIndex)
    }

    fun syncNotebookToCustomFolder(notebookId: String): Boolean {
        val treeUri = StorageSettings.getNotebookFolderUri(appContext) ?: return false
        val nb = getNotebook(notebookId) ?: return false
        val bundle = buildNotebookBundleSnapshot(notebookId) ?: return false
        val targetSubfolder = NotebookArchiveCodec.cleanFolderPath(bundle.folderName)
        val targetFileName = resolveUniqueCleanArchiveName(bundle.id, bundle.title, nb.folderId)

        // Remove previous synced copy if notebook was renamed or moved to another folder
        val prev = StorageSettings.getSyncedNotebookLocation(appContext, bundle.id)
        if (prev != null) {
            val sameFolder = (prev.first == null && targetSubfolder == null) ||
                (prev.first != null && targetSubfolder != null && prev.first.equals(targetSubfolder, ignoreCase = true))
            val sameFile = prev.second.equals(targetFileName, ignoreCase = true)
            if (!sameFolder || !sameFile) {
                StorageSettings.deleteFileInSubfolder(appContext, treeUri, prev.first, prev.second)
            }
        }

        // Also clean up any legacy random-ID suffixed backups (`*__<shortId>.inkcraft` / `.notesalt`)
        StorageSettings.deleteFilesMatchingSuffixesInTree(
            appContext,
            treeUri,
            NotebookArchiveCodec.legacyIdSuffixes(bundle.id),
        )

        StorageSettings.writeFileInSubfolder(
            context = appContext,
            treeUri = treeUri,
            subfolderName = targetSubfolder,
            fileName = targetFileName,
            mimeType = NotebookArchiveCodec.MIME_TYPE,
        ) { out ->
            NotebookArchiveCodec.writeArchive(bundle, out)
        }
        StorageSettings.setSyncedNotebookLocation(appContext, bundle.id, targetSubfolder, targetFileName)
        return true
    }

    fun syncAllNotebooksToCustomFolder(): Int {
        if (StorageSettings.getNotebookFolderUri(appContext) == null) return 0
        val all = listNotebooks(null)
        var synced = 0
        for (nb in all) {
            if (runCatching { syncNotebookToCustomFolder(nb.id) }.getOrDefault(false)) {
                synced++
            }
        }
        return synced
    }

    fun countArchivesInCustomFolder(): Int {
        val treeUri = StorageSettings.getNotebookFolderUri(appContext) ?: return 0
        return StorageSettings.listFilesRecursiveInTree(
            appContext,
            treeUri,
            NotebookArchiveCodec.SUPPORTED_EXTENSIONS,
        ).size
    }

    fun restoreNotebooksFromCustomFolder(): Int {
        val treeUri = StorageSettings.getNotebookFolderUri(appContext) ?: return 0
        val entries = StorageSettings.listFilesRecursiveInTree(
            appContext,
            treeUri,
            NotebookArchiveCodec.SUPPORTED_EXTENSIONS,
        )
        var restored = 0
        for (entry in entries) {
            val rawBundle = runCatching {
                appContext.contentResolver.openInputStream(entry.docUri)?.use { input ->
                    NotebookArchiveCodec.readArchive(input)
                }
            }.getOrNull() ?: continue
            // If archive came from a subfolder and metadata folderName was blank, preserve the subfolder
            val bundle = if (rawBundle.folderName.isNullOrBlank() && !entry.subfolderName.isNullOrBlank()) {
                rawBundle.copy(folderName = entry.subfolderName)
            } else {
                rawBundle
            }
            if (importNotebookBundleIfNewer(bundle)) {
                StorageSettings.setSyncedNotebookLocation(
                    appContext,
                    bundle.id,
                    entry.subfolderName,
                    entry.fileName,
                )
                restored++
            }
        }
        return restored
    }

    @Synchronized
    fun getFolderNameById(folderId: String?): String? {
        if (folderId.isNullOrBlank()) return null
        dbHelper.readableDatabase.rawQuery(
            "SELECT name FROM folders WHERE id = ?",
            arrayOf(folderId),
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    @Synchronized
    fun getFolderPathSegments(folderId: String?): List<String> {
        if (folderId.isNullOrBlank()) return emptyList()
        val byId = listFolders().associateBy { it.id }
        return FolderTreeHelper.buildPathSegments(folderId, byId)
    }

    @Synchronized
    fun getFolderPathString(folderId: String?, separator: String = "/"): String? {
        val segs = getFolderPathSegments(folderId)
        return if (segs.isEmpty()) null else segs.joinToString(separator)
    }

    /**
     * Returns a filesystem-safe slash-separated nested folder path where each individual folder
     * segment is sanitized first (so a literal `/` inside a single folder's name does not split
     * into two directories, while true nested subfolders join as `parent/child`).
     */
    @Synchronized
    fun getCleanFolderPathString(folderId: String?): String? {
        val segs = getFolderPathSegments(folderId).mapNotNull { NotebookArchiveCodec.cleanFolderName(it) }
        return if (segs.isEmpty()) null else segs.joinToString("/")
    }

    /**
     * Lightweight SQLite scan returning per-page ink/image/PDF complexity metrics
     * for instant PDF export size estimation without decoding bitmaps or shapes.
     */
    @Synchronized
    fun getNotebookExportComplexity(notebookId: String): List<com.notesalternative.app.model.PdfExportQuality.PageComplexityStats> {
        val out = mutableListOf<com.notesalternative.app.model.PdfExportQuality.PageComplexityStats>()
        val db = dbHelper.readableDatabase
        val pageRows = mutableListOf<Triple<String, Boolean, Int>>()
        db.rawQuery(
            """
            SELECT id, pdf_page_index, COALESCE(LENGTH(shapes_blob), 0)
            FROM pages
            WHERE notebook_id = ?
            ORDER BY page_index ASC
            """.trimIndent(),
            arrayOf(notebookId),
        ).use { c ->
            while (c.moveToNext()) {
                pageRows += Triple(c.getString(0), c.getInt(1) >= 0, c.getInt(2))
            }
        }
        val nb = getNotebook(notebookId)
        val sourcePdfBytes = nb?.pdfPath?.let { p ->
            val f = File(p)
            if (f.exists()) f.length() else 0L
        } ?: 0L
        val pdfBackedPageCount = pageRows.count { it.second }.coerceAtLeast(1)
        val perPdfPageShare = if (sourcePdfBytes > 0L) sourcePdfBytes / pdfBackedPageCount else 0L
        for ((pageId, isPdf, blobLen) in pageRows) {
            var imgCount = 0
            var imgBytes = 0L
            db.rawQuery(
                "SELECT file_path FROM page_images WHERE page_id = ?",
                arrayOf(pageId),
            ).use { ic ->
                while (ic.moveToNext()) {
                    imgCount++
                    val f = File(ic.getString(0))
                    if (f.exists()) imgBytes += f.length()
                }
            }
            out += com.notesalternative.app.model.PdfExportQuality.PageComplexityStats(
                isPdfPage = isPdf,
                shapesBlobBytes = blobLen,
                imageCount = imgCount,
                totalImageBytes = imgBytes,
                sourcePdfShareBytes = if (isPdf) perPdfPageShare else 0L,
            )
        }
        return out
    }

    @Synchronized
    private fun buildNotebookBundleSnapshot(notebookId: String): NotebookArchiveCodec.NotebookBundle? {
        val nb = getNotebook(notebookId) ?: return null
        val folderName = getCleanFolderPathString(nb.folderId)
        val pageRecords = listPages(notebookId)
        val pageBundles = pageRecords.map { p ->
            NotebookArchiveCodec.PageBundle(
                id = p.id,
                pageIndex = p.pageIndex,
                template = p.template,
                pdfPageIndex = p.pdfPageIndex,
                widthPx = p.widthPx,
                heightPx = p.heightPx,
                updatedAt = p.updatedAt,
                shapesBlob = loadRawShapesBlob(p.id),
                title = p.title,
                isBookmarked = p.isBookmarked,
                customTemplateId = p.customTemplateId,
            )
        }
        val referencedCustomIds = LinkedHashSet<String>().apply {
            nb.defaultCustomTemplateId?.let { add(it) }
            pageRecords.mapNotNull { it.customTemplateId }.forEach { add(it) }
        }
        val customTemplateBundles = referencedCustomIds.mapNotNull { cid ->
            val rec = CustomTemplateStore.getTemplate(appContext, cid) ?: return@mapNotNull null
            val f = CustomTemplateStore.getTemplateFile(appContext, rec)
            if (!f.exists()) return@mapNotNull null
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@mapNotNull null
            NotebookArchiveCodec.CustomTemplateBundle(
                id = rec.id,
                name = rec.name,
                fileName = rec.fileName,
                isPdf = rec.isPdf,
                fileBytes = bytes,
            )
        }
        val imgBundles = mutableListOf<NotebookArchiveCodec.ImageBundle>()
        for (p in pageRecords) {
            for (img in listPageImages(p.id)) {
                val f = File(img.filePath)
                if (!f.exists()) continue
                val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
                imgBundles += NotebookArchiveCodec.ImageBundle(
                    id = img.id,
                    pageId = img.pageId,
                    entryName = "${img.id}.png",
                    x = img.x,
                    y = img.y,
                    width = img.width,
                    height = img.height,
                    zOrder = img.zOrder,
                    fileBytes = bytes,
                    locked = img.locked,
                )
            }
        }
        val pdfBytes = nb.pdfPath?.let { path ->
            val f = File(path)
            if (f.exists()) runCatching { f.readBytes() }.getOrNull() else null
        }
        return NotebookArchiveCodec.NotebookBundle(
            id = nb.id,
            title = nb.title,
            folderName = folderName,
            defaultTemplate = nb.defaultTemplate,
            createdAt = nb.createdAt,
            updatedAt = nb.updatedAt,
            pages = pageBundles,
            images = imgBundles,
            pdfBytes = pdfBytes,
            defaultCustomTemplateId = nb.defaultCustomTemplateId,
            customTemplates = customTemplateBundles,
        )
    }

    @Synchronized
    private fun importNotebookBundleIfNewer(bundle: NotebookArchiveCodec.NotebookBundle): Boolean {
        val existing = getNotebook(bundle.id)
        if (existing != null && existing.updatedAt >= bundle.updatedAt) {
            return false
        }

        // Automatically install any embedded Custom User Templates before restoring notebook rows
        for (ct in bundle.customTemplates) {
            runCatching {
                CustomTemplateStore.installTemplateFromArchive(
                    context = appContext,
                    id = ct.id,
                    name = ct.name,
                    fileName = ct.fileName,
                    isPdf = ct.isPdf,
                    bytes = ct.fileBytes,
                )
            }
        }

        val folderSegments = FolderTreeHelper.parseFolderPathSegments(bundle.folderName)
        val folderId = if (folderSegments.isNotEmpty()) findOrCreateFolderPath(folderSegments)?.id else null
        val pdfPath = if (bundle.pdfBytes != null) {
            val dest = File(pdfStorageDir, "${bundle.id}.pdf")
            NotebookArchiveCodec.writeBytesToFile(bundle.pdfBytes, dest)
            dest.absolutePath
        } else {
            null
        }

        val defaultTplRef = CustomTemplateStore.toTemplateRef(bundle.defaultTemplate, bundle.defaultCustomTemplateId)
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            if (existing != null) {
                db.delete("notebooks", "id = ?", arrayOf(bundle.id))
            }
            db.insertOrThrow("notebooks", null, ContentValues().apply {
                put("id", bundle.id)
                if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
                put("title", bundle.title)
                put("default_template", defaultTplRef)
                if (pdfPath != null) put("pdf_path", pdfPath) else putNull("pdf_path")
                put("created_at", bundle.createdAt)
                put("updated_at", bundle.updatedAt)
            })
            val pagesToInsert = if (bundle.pages.isEmpty()) {
                listOf(
                    NotebookArchiveCodec.PageBundle(
                        id = UUID.randomUUID().toString(),
                        pageIndex = 0,
                        template = bundle.defaultTemplate,
                        pdfPageIndex = -1,
                        widthPx = 0,
                        heightPx = 0,
                        updatedAt = bundle.updatedAt,
                        shapesBlob = ByteArray(0),
                        customTemplateId = bundle.defaultCustomTemplateId,
                    ),
                )
            } else {
                bundle.pages
            }
            for (p in pagesToInsert) {
                db.insertOrThrow("pages", null, ContentValues().apply {
                    put("id", p.id)
                    put("notebook_id", bundle.id)
                    put("page_index", p.pageIndex)
                    put("template", CustomTemplateStore.toTemplateRef(p.template, p.customTemplateId))
                    put("pdf_page_index", p.pdfPageIndex)
                    put("width_px", p.widthPx)
                    put("height_px", p.heightPx)
                    put("shapes_blob", p.shapesBlob)
                    put("updated_at", p.updatedAt)
                    put("title", p.title)
                    put("bookmarked", if (p.isBookmarked) 1 else 0)
                })
            }
            for (img in bundle.images) {
                val destImg = File(imageStorageDir, "${img.id}.png")
                NotebookArchiveCodec.writeBytesToFile(img.fileBytes, destImg)
                db.insertWithOnConflict(
                    "page_images",
                    null,
                    ContentValues().apply {
                        put("id", img.id)
                        put("page_id", img.pageId)
                        put("file_path", destImg.absolutePath)
                        put("x", img.x)
                        put("y", img.y)
                        put("width", img.width)
                        put("height", img.height)
                        put("z_order", img.zOrder)
                        put("locked", if (img.locked) 1 else 0)
                    },
                    android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return true
    }

    /**
     * Serializes a complete notebook into an in-memory `.notesalt` archive byte array (used by
     * Google Drive Sync to upload clean folder-mirrored backups).
     */
    fun exportNotebookArchiveBytes(notebookId: String): ByteArray? {
        val bundle = buildNotebookBundleSnapshot(notebookId) ?: return null
        val baos = java.io.ByteArrayOutputStream(64 * 1024)
        NotebookArchiveCodec.writeArchive(bundle, baos)
        return baos.toByteArray()
    }

    /**
     * Restores a `.notesalt` archive from [inputStream] (optionally overriding its folder path from
     * a cloud/Drive folder tree) if it is missing locally or newer than the local notebook.
     */
    fun importNotebookArchiveIfNewer(
        inputStream: java.io.InputStream,
        overrideFolderPath: String? = null,
    ): Boolean {
        val parsed = NotebookArchiveCodec.readArchive(inputStream) ?: return false
        val effective = if (!overrideFolderPath.isNullOrBlank()) {
            parsed.copy(folderName = overrideFolderPath)
        } else {
            parsed
        }
        return importNotebookBundleIfNewer(effective)
    }

    @Synchronized
    fun loadRawShapesBlob(pageId: String): ByteArray {
        dbHelper.readableDatabase.rawQuery(
            "SELECT shapes_blob FROM pages WHERE id = ?",
            arrayOf(pageId),
        ).use { c ->
            if (!c.moveToFirst() || c.isNull(0)) return ByteArray(0)
            return c.getBlob(0) ?: ByteArray(0)
        }
    }

    // ---- Offline Handwriting OCR Index Cache (SQLite v9) ----

    data class CachedPageOcrRow(
        val pageId: String,
        val languageTag: String,
        val pageUpdatedAt: Long,
        val linesJson: String,
    )

    @Synchronized
    fun listNotebookPageInkLengths(notebookId: String): Map<String, Int> {
        val out = HashMap<String, Int>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT id, COALESCE(LENGTH(shapes_blob), 0) FROM pages WHERE notebook_id = ?",
            arrayOf(notebookId),
        ).use { c ->
            while (c.moveToNext()) {
                out[c.getString(0)] = c.getInt(1)
            }
        }
        return out
    }

    @Synchronized
    fun loadNotebookOcrCache(notebookId: String, languageTag: String): Map<String, CachedPageOcrRow> {
        val out = HashMap<String, CachedPageOcrRow>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT o.page_id, o.language_tag, o.page_updated_at, o.lines_json
            FROM page_ocr_index o
            INNER JOIN pages p ON p.id = o.page_id
            WHERE p.notebook_id = ? AND o.language_tag = ?
            """.trimIndent(),
            arrayOf(notebookId, languageTag),
        ).use { c ->
            while (c.moveToNext()) {
                val row = CachedPageOcrRow(
                    pageId = c.getString(0),
                    languageTag = c.getString(1),
                    pageUpdatedAt = c.getLong(2),
                    linesJson = c.getString(3) ?: "[]",
                )
                out[row.pageId] = row
            }
        }
        return out
    }

    @Synchronized
    fun savePageOcrCache(
        pageId: String,
        languageTag: String,
        pageUpdatedAt: Long,
        linesJson: String,
    ) {
        val cv = ContentValues().apply {
            put("page_id", pageId)
            put("language_tag", languageTag)
            put("page_updated_at", pageUpdatedAt)
            put("lines_json", linesJson)
            put("indexed_at", System.currentTimeMillis())
        }
        runCatching {
            dbHelper.writableDatabase.insertWithOnConflict(
                "page_ocr_index",
                null,
                cv,
                android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    @Synchronized
    fun clearNotebookOcrCache(notebookId: String) {
        runCatching {
            dbHelper.writableDatabase.execSQL(
                "DELETE FROM page_ocr_index WHERE page_id IN (SELECT id FROM pages WHERE notebook_id = ?)",
                arrayOf(notebookId),
            )
        }
    }

    companion object {
        const val TRASH_RETENTION_DAYS = 30
        const val TRASH_RETENTION_MS = TRASH_RETENTION_DAYS * 24L * 60L * 60L * 1000L
        private const val CUSTOM_FOLDER_SYNC_DEBOUNCE_MS = 3_500L

        @Volatile
        private var instance: NoteRepository? = null

        fun getInstance(context: Context): NoteRepository {
            return instance ?: synchronized(this) {
                instance ?: NoteRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
