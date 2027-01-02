package com.notesalternative.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.notesalternative.app.model.FolderTreeHelper
import com.notesalternative.app.model.NotebookRecord
import com.notesalternative.app.net.GoogleDriveApiClient
import com.notesalternative.app.net.GoogleDriveAuthManager
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Folder-tree-preserving Google Drive backup & restore orchestrator:
 *  - Mirrors the user's exact nested folder hierarchy under `<Root>/Notebooks/<Folder>/<Title>.notesalt`
 *    (full lossless editable backup) and optionally `<Root>/PDFs/<Folder>/<Title>.pdf` (razor-sharp
 *    vector PDF copies readable directly from Google Drive on phone/laptop!).
 *  - Tracks incremental per-notebook sync fingerprints so unchanged notebooks skip in 0 ms.
 *  - Supports full folder-tree Restore from Google Drive without duplicating up-to-date local notebooks.
 */
object GoogleDriveSyncManager {

    private const val PREFS_SYNC_STATE = "notes_alt_gdrive_sync_fingerprints"
    private const val PREFS_FOLDER_IDS = "notes_alt_gdrive_folder_ids"
    private const val KEY_PENDING_SYNC_IDS = "__pending_sync_notebook_ids__"

    /**
     * Global serialization lock ensuring manual Sync, background Wi-Fi auto-sync, zip backup
     * upload, and Restore NEVER race each other to create duplicate Google Drive folders.
     */
    private val driveSyncLock = ReentrantLock()

    private val bgSyncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "GDriveQuietSync").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val inFlightNotebookIds = ConcurrentHashMap.newKeySet<String>()

    /**
     * Loads persistently cached `(parentId/folderName) -> driveFolderId` mappings so Google Drive's
     * eventual-consistency search lag can NEVER cause a second duplicate folder to be created.
     * Verifies the cached root folder ID with a strongly-consistent `GET /files/{id}` check; if the
     * user deleted or trashed the root folder in Drive, resets both folder cache and sync fingerprints
     * so all notebooks cleanly re-upload into a single fresh root folder.
     */
    private fun prepareVerifiedFolderCache(
        context: Context,
        accessToken: String,
        rootFolderName: String,
        fpPrefs: android.content.SharedPreferences?,
    ): HashMap<String, String> {
        val cachePrefs = context.applicationContext.getSharedPreferences(PREFS_FOLDER_IDS, Context.MODE_PRIVATE)
        val cache = HashMap<String, String>()
        for ((k, v) in cachePrefs.all) {
            if (v is String && v.isNotBlank()) {
                cache[k] = v
            }
        }
        val rootKey = "root/${rootFolderName.trim()}"
        val cachedRootId = cache[rootKey]
        if (cachedRootId != null && !GoogleDriveApiClient.isFolderAlive(accessToken, cachedRootId)) {
            cache.clear()
            cachePrefs.edit().clear().apply()
            // Root folder was manually deleted/trashed in Drive: reset notebook fingerprints so they re-upload
            if (fpPrefs != null) {
                val pending = fpPrefs.getStringSet(KEY_PENDING_SYNC_IDS, emptySet()).orEmpty().toSet()
                fpPrefs.edit().clear().apply {
                    if (pending.isNotEmpty()) putStringSet(KEY_PENDING_SYNC_IDS, pending)
                }.apply()
            }
        }
        return cache
    }

    private fun persistFolderCache(context: Context, folderCache: Map<String, String>) {
        if (folderCache.isEmpty()) return
        val editor = context.applicationContext
            .getSharedPreferences(PREFS_FOLDER_IDS, Context.MODE_PRIVATE)
            .edit()
        for ((k, v) in folderCache) {
            if (k.isNotBlank() && v.isNotBlank()) {
                editor.putString(k, v)
            }
        }
        editor.apply()
    }

    fun getPendingSyncNotebookIds(context: Context): Set<String> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_PENDING_SYNC_IDS, emptySet()).orEmpty().toSet()
    }

    fun getPendingSyncCount(context: Context): Int = getPendingSyncNotebookIds(context).size

    fun markNotebookPendingSync(context: Context, notebookId: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
        val next = LinkedHashSet(prefs.getStringSet(KEY_PENDING_SYNC_IDS, emptySet()).orEmpty())
        if (next.add(notebookId)) {
            prefs.edit().putStringSet(KEY_PENDING_SYNC_IDS, next).apply()
        }
    }

    fun clearNotebookPendingSync(context: Context, notebookId: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
        val cur = prefs.getStringSet(KEY_PENDING_SYNC_IDS, emptySet()).orEmpty()
        if (notebookId in cur) {
            val next = LinkedHashSet(cur)
            next.remove(notebookId)
            prefs.edit().putStringSet(KEY_PENDING_SYNC_IDS, next).apply()
        }
    }

    fun clearAllPendingSync(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PENDING_SYNC_IDS)
            .apply()
    }

    fun isConnectedToWifi(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Quietly syncs a single edited notebook in the background when Google Drive Auto-Sync on Wi-Fi
     * is enabled. If offline or not on Wi-Fi, queues [notebookId] in persistent pending state so it
     * uploads automatically on the next Wi-Fi session without waiting for the 10-minute cooldown.
     */
    fun enqueueQuietWifiSyncForNotebook(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
    ) {
        val appCtx = context.applicationContext
        val snap = GoogleDriveAuthManager.getSettingsSnapshot(appCtx)
        if (!snap.isConnected || !snap.autoSyncWifiEnabled) return
        markNotebookPendingSync(appCtx, notebookId)
        if (!isConnectedToWifi(appCtx)) return
        if (!inFlightNotebookIds.add(notebookId)) return
        bgSyncExecutor.execute {
            try {
                if (isConnectedToWifi(appCtx) && !driveSyncLock.isLocked) {
                    val uploaded = syncSingleNotebook(appCtx, repository, notebookId)
                    if (uploaded) {
                        clearNotebookPendingSync(appCtx, notebookId)
                    }
                }
            } catch (_: Throwable) {
                // Remains in pending queue for automatic retry next time Wi-Fi is available
            } finally {
                inFlightNotebookIds.remove(notebookId)
            }
        }
    }

    fun syncSingleNotebook(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        forceFullSync: Boolean = false,
    ): Boolean = driveSyncLock.withLock {
        val appCtx = context.applicationContext
        val settings = GoogleDriveAuthManager.getSettingsSnapshot(appCtx)
        if (!settings.isConnected) return false
        val nb = repository.listNotebooks(folderId = null).firstOrNull { it.id == notebookId } ?: return false
        val accessToken = GoogleDriveAuthManager.getValidAccessToken(appCtx)
        val fpPrefs = appCtx.getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
        val folderCache = prepareVerifiedFolderCache(appCtx, accessToken, settings.rootFolderName, fpPrefs)
        val quality = AppUiPrefs.getPdfExportQuality(appCtx)

        val uploaded = try {
            syncNotebookInternal(
                context = appCtx,
                repository = repository,
                nb = nb,
                settings = settings,
                accessToken = accessToken,
                folderCache = folderCache,
                fpPrefs = fpPrefs,
                quality = quality,
                forceFullSync = forceFullSync,
                isCancelled = null,
            )
        } finally {
            persistFolderCache(appCtx, folderCache)
        }
        if (uploaded) {
            GoogleDriveAuthManager.recordSyncResult(appCtx, "Auto-synced ${nb.title}")
        }
        clearNotebookPendingSync(appCtx, notebookId)
        return true
    }

    fun computeNotebookSyncFingerprint(
        nb: NotebookRecord,
        cleanFolderPath: String?,
        syncNotesaltEnabled: Boolean,
        syncPdfEnabled: Boolean,
    ): String {
        return "${nb.updatedAt}|${cleanFolderPath.orEmpty()}|${nb.title}|$syncNotesaltEnabled|$syncPdfEnabled"
    }

    /**
     * Returns the set of notebook IDs whose latest saved version is confirmed synced to Google Drive.
     * Runs locally against persisted sync fingerprints in O(N) with zero network calls.
     */
    fun getSyncedNotebookIds(
        context: Context,
        notebooks: List<NotebookRecord>,
        folderPathLookup: (String?) -> String?,
    ): Set<String> {
        val appCtx = context.applicationContext
        val settings = GoogleDriveAuthManager.getSettingsSnapshot(appCtx)
        if (!settings.isConnected || notebooks.isEmpty()) return emptySet()
        val fpPrefs = appCtx.getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
        val pendingIds = fpPrefs.getStringSet(KEY_PENDING_SYNC_IDS, emptySet()).orEmpty()
        val folderPathMemo = HashMap<String?, String?>()
        val synced = HashSet<String>()
        for (nb in notebooks) {
            if (nb.id in pendingIds) continue
            val savedFp = fpPrefs.getString(nb.id, null) ?: continue
            val cleanPath = folderPathMemo.getOrPut(nb.folderId) { folderPathLookup(nb.folderId) }
            val currentFp = computeNotebookSyncFingerprint(
                nb = nb,
                cleanFolderPath = cleanPath,
                syncNotesaltEnabled = settings.syncNotesaltEnabled,
                syncPdfEnabled = settings.syncPdfEnabled,
            )
            if (savedFp == currentFp) {
                synced += nb.id
            }
        }
        return synced
    }

    private fun syncNotebookInternal(
        context: Context,
        repository: NoteRepository,
        nb: NotebookRecord,
        settings: GoogleDriveAuthManager.DriveSettingsSnapshot,
        accessToken: String,
        folderCache: HashMap<String, String>,
        fpPrefs: android.content.SharedPreferences,
        quality: com.notesalternative.app.model.PdfExportQuality,
        forceFullSync: Boolean,
        isCancelled: (() -> Boolean)?,
    ): Boolean {
        val cleanFolderPath = repository.getCleanFolderPathString(nb.folderId)
        val folderSegments = FolderTreeHelper.parseFolderPathSegments(cleanFolderPath)
        val fingerprint = computeNotebookSyncFingerprint(
            nb = nb,
            cleanFolderPath = cleanFolderPath,
            syncNotesaltEnabled = settings.syncNotesaltEnabled,
            syncPdfEnabled = settings.syncPdfEnabled,
        )
        val prevFp = fpPrefs.getString(nb.id, null)
        if (!forceFullSync && prevFp == fingerprint) {
            return false
        }
        val baseName = NotebookArchiveCodec.cleanArchiveBaseName(nb.title)
        if (settings.syncNotesaltEnabled) {
            val archiveBytes = repository.exportNotebookArchiveBytes(nb.id)
                ?: throw IllegalStateException("Could not export archive for ${nb.title}")
            val targetFolderId = GoogleDriveApiClient.ensureFolderPath(
                accessToken = accessToken,
                segments = listOf(settings.rootFolderName, "Notebooks") + folderSegments,
                folderCache = folderCache,
            )
            persistFolderCache(context, folderCache)
            GoogleDriveApiClient.upsertFile(
                accessToken = accessToken,
                parentFolderId = targetFolderId,
                fileName = "$baseName${NotebookArchiveCodec.FILE_EXTENSION}",
                mimeType = NotebookArchiveCodec.MIME_TYPE,
                contentBytes = archiveBytes,
            )
        }
        if (settings.syncPdfEnabled) {
            val pdfFile: File = NoteExporter.exportNotebookPdf(
                context = context,
                repository = repository,
                notebookId = nb.id,
                notebookTitle = nb.title,
                fallbackWidthPx = 1754,
                fallbackHeightPx = 2480,
                destinationUri = null,
                quality = quality,
                isCancelled = isCancelled,
            )?.takeIf { it.exists() }
                ?: throw IllegalStateException("Could not export PDF for ${nb.title}")
            try {
                val pdfFolderId = GoogleDriveApiClient.ensureFolderPath(
                    accessToken = accessToken,
                    segments = listOf(settings.rootFolderName, "PDFs") + folderSegments,
                    folderCache = folderCache,
                )
                persistFolderCache(context, folderCache)
                GoogleDriveApiClient.upsertFileStreaming(
                    accessToken = accessToken,
                    parentFolderId = pdfFolderId,
                    fileName = "$baseName.pdf",
                    mimeType = "application/pdf",
                    file = pdfFile,
                )
            } finally {
                runCatching { pdfFile.delete() }
            }
        }
        fpPrefs.edit().putString(nb.id, fingerprint).apply()
        return true
    }

    data class SyncReport(
        val uploadedCount: Int,
        val skippedUnchangedCount: Int,
        val failedCount: Int,
        val lastError: String? = null,
    )

    data class RestoreReport(
        val restoredCount: Int,
        val skippedUpToDateCount: Int,
        val failedCount: Int,
        val lastError: String? = null,
    )

    fun syncAllNotebooks(
        context: Context,
        repository: NoteRepository,
        forceFullSync: Boolean = false,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((done: Int, total: Int, statusText: String) -> Unit)? = null,
    ): SyncReport = driveSyncLock.withLock {
        val settings = GoogleDriveAuthManager.getSettingsSnapshot(context)
        val accessToken = GoogleDriveAuthManager.getValidAccessToken(context)
        val notebooks = repository.listNotebooks(folderId = null)
        val total = notebooks.size.coerceAtLeast(1)
        val fpPrefs = context.applicationContext.getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
        if (forceFullSync) {
            context.applicationContext.getSharedPreferences(PREFS_FOLDER_IDS, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
        val folderCache = prepareVerifiedFolderCache(context, accessToken, settings.rootFolderName, fpPrefs)
        val quality = AppUiPrefs.getPdfExportQuality(context)

        var uploaded = 0
        var skipped = 0
        var failed = 0
        var lastErr: String? = null

        try {
            notebooks.forEachIndexed { idx, nb ->
                if (isCancelled?.invoke() == true) {
                    throw NoteExporter.ExportCancelledException()
                }
                onProgress?.invoke(idx + 1, total, "Syncing ${nb.title}...")
                try {
                    val didUpload = syncNotebookInternal(
                        context = context,
                        repository = repository,
                        nb = nb,
                        settings = settings,
                        accessToken = accessToken,
                        folderCache = folderCache,
                        fpPrefs = fpPrefs,
                        quality = quality,
                        forceFullSync = forceFullSync,
                        isCancelled = isCancelled,
                    )
                    clearNotebookPendingSync(context, nb.id)
                    if (didUpload) {
                        uploaded++
                    } else {
                        skipped++
                        onProgress?.invoke(idx + 1, total, "Up to date: ${nb.title}")
                    }
                } catch (cancelled: NoteExporter.ExportCancelledException) {
                    throw cancelled
                } catch (t: Throwable) {
                    t.printStackTrace()
                    failed++
                    lastErr = t.message
                }
            }
        } finally {
            persistFolderCache(context, folderCache)
        }
        if (failed == 0) {
            clearAllPendingSync(context)
        }

        val summary = buildString {
            append("$uploaded uploaded")
            if (skipped > 0) append(", $skipped up to date")
            if (failed > 0) append(", $failed failed")
        }
        GoogleDriveAuthManager.recordSyncResult(context, summary)
        return SyncReport(uploaded, skipped, failed, lastErr)
    }

    fun restoreFromDrive(
        context: Context,
        repository: NoteRepository,
        isCancelled: (() -> Boolean)? = null,
        onProgress: ((done: Int, total: Int, statusText: String) -> Unit)? = null,
    ): RestoreReport = driveSyncLock.withLock {
        val settings = GoogleDriveAuthManager.getSettingsSnapshot(context)
        val accessToken = GoogleDriveAuthManager.getValidAccessToken(context)

        onProgress?.invoke(0, 1, "Scanning Google Drive folders...")
        val rootId = GoogleDriveApiClient.findChildByName(
            accessToken = accessToken,
            parentId = "root",
            name = settings.rootFolderName,
            onlyFolder = true,
        ) ?: return RestoreReport(0, 0, 0, "No '${settings.rootFolderName}' folder found in Google Drive")

        val notebooksFolderId = GoogleDriveApiClient.findChildByName(
            accessToken = accessToken,
            parentId = rootId,
            name = "Notebooks",
            onlyFolder = true,
        ) ?: rootId

        val remoteFiles = GoogleDriveApiClient.listFilesRecursive(accessToken, notebooksFolderId)
            .filter { f ->
                val lower = f.name.lowercase()
                NotebookArchiveCodec.SUPPORTED_EXTENSIONS.any { lower.endsWith(it) }
            }
        if (remoteFiles.isEmpty()) {
            return RestoreReport(0, 0, 0, "No .notesalt backups found in Google Drive")
        }

        var restored = 0
        var skipped = 0
        var failed = 0
        var lastErr: String? = null
        val total = remoteFiles.size

        remoteFiles.forEachIndexed { idx, remote ->
            if (isCancelled?.invoke() == true) {
                throw NoteExporter.ExportCancelledException()
            }
            onProgress?.invoke(idx + 1, total, "Restoring ${remote.name}...")
            try {
                val bytes = GoogleDriveApiClient.downloadFileBytes(accessToken, remote.id)
                val imported = repository.importNotebookArchiveIfNewer(
                    inputStream = ByteArrayInputStream(bytes),
                    overrideFolderPath = remote.relativeFolderPath,
                )
                if (imported) restored++ else skipped++
            } catch (cancelled: NoteExporter.ExportCancelledException) {
                throw cancelled
            } catch (t: Throwable) {
                t.printStackTrace()
                failed++
                lastErr = t.message
            }
        }
        return RestoreReport(restored, skipped, failed, lastErr)
    }

    /**
     * Streams a full library `.zip` backup snapshot directly into `<Root>/Backups/<fileName>` on Google Drive.
     * Returns the Drive folder path where the backup was uploaded.
     */
    fun uploadZipBackupFile(
        context: Context,
        zipFile: File,
        fileName: String,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): String = driveSyncLock.withLock {
        val settings = GoogleDriveAuthManager.getSettingsSnapshot(context)
        val accessToken = GoogleDriveAuthManager.getValidAccessToken(context)
        val folderCache = prepareVerifiedFolderCache(context, accessToken, settings.rootFolderName, null)
        val backupFolderId = GoogleDriveApiClient.ensureFolderPath(
            accessToken = accessToken,
            segments = listOf(settings.rootFolderName, "Backups"),
            folderCache = folderCache,
        )
        persistFolderCache(context, folderCache)
        GoogleDriveApiClient.upsertFileStreaming(
            accessToken = accessToken,
            parentFolderId = backupFolderId,
            fileName = fileName,
            mimeType = "application/zip",
            file = zipFile,
            onBytesSent = onProgress,
        )
        return "${settings.rootFolderName}/Backups/$fileName"
    }

    fun clearSyncCache(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        context.applicationContext
            .getSharedPreferences(PREFS_FOLDER_IDS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }
}
