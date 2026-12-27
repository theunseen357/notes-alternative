package com.notesalternative.app.data

import android.content.Context
import com.notesalternative.app.model.FolderTreeHelper
import com.notesalternative.app.net.GoogleDriveApiClient
import com.notesalternative.app.net.GoogleDriveAuthManager
import java.io.ByteArrayInputStream
import java.io.File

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
    ): SyncReport {
        val settings = GoogleDriveAuthManager.getSettingsSnapshot(context)
        val accessToken = GoogleDriveAuthManager.getValidAccessToken(context)
        val notebooks = repository.listNotebooks(folderId = null)
        val total = notebooks.size.coerceAtLeast(1)
        val folderCache = HashMap<String, String>()
        val fpPrefs = context.applicationContext.getSharedPreferences(PREFS_SYNC_STATE, Context.MODE_PRIVATE)
        val quality = AppUiPrefs.getPdfExportQuality(context)

        var uploaded = 0
        var skipped = 0
        var failed = 0
        var lastErr: String? = null

        notebooks.forEachIndexed { idx, nb ->
            if (isCancelled?.invoke() == true) {
                throw NoteExporter.ExportCancelledException()
            }
            val cleanFolderPath = repository.getCleanFolderPathString(nb.folderId)
            val folderSegments = FolderTreeHelper.parseFolderPathSegments(cleanFolderPath)
            val fingerprint = "${nb.updatedAt}|${cleanFolderPath.orEmpty()}|${nb.title}|${settings.syncNotesaltEnabled}|${settings.syncPdfEnabled}"
            val prevFp = fpPrefs.getString(nb.id, null)
            if (!forceFullSync && prevFp == fingerprint) {
                skipped++
                onProgress?.invoke(idx + 1, total, "Up to date: ${nb.title}")
                return@forEachIndexed
            }

            onProgress?.invoke(idx + 1, total, "Syncing ${nb.title}...")
            try {
                val baseName = NotebookArchiveCodec.cleanArchiveBaseName(nb.title)
                if (settings.syncNotesaltEnabled) {
                    val archiveBytes = repository.exportNotebookArchiveBytes(nb.id)
                    if (archiveBytes != null) {
                        val targetFolderId = GoogleDriveApiClient.ensureFolderPath(
                            accessToken = accessToken,
                            segments = listOf(settings.rootFolderName, "Notebooks") + folderSegments,
                            folderCache = folderCache,
                        )
                        GoogleDriveApiClient.upsertFile(
                            accessToken = accessToken,
                            parentFolderId = targetFolderId,
                            fileName = "$baseName${NotebookArchiveCodec.FILE_EXTENSION}",
                            mimeType = NotebookArchiveCodec.MIME_TYPE,
                            contentBytes = archiveBytes,
                        )
                    }
                }
                if (settings.syncPdfEnabled) {
                    val pdfFile: File? = NoteExporter.exportNotebookPdf(
                        context = context,
                        repository = repository,
                        notebookId = nb.id,
                        notebookTitle = nb.title,
                        fallbackWidthPx = 1754,
                        fallbackHeightPx = 2480,
                        destinationUri = null,
                        quality = quality,
                        isCancelled = isCancelled,
                    )
                    if (pdfFile != null && pdfFile.exists()) {
                        try {
                            val pdfBytes = pdfFile.readBytes()
                            val pdfFolderId = GoogleDriveApiClient.ensureFolderPath(
                                accessToken = accessToken,
                                segments = listOf(settings.rootFolderName, "PDFs") + folderSegments,
                                folderCache = folderCache,
                            )
                            GoogleDriveApiClient.upsertFile(
                                accessToken = accessToken,
                                parentFolderId = pdfFolderId,
                                fileName = "$baseName.pdf",
                                mimeType = "application/pdf",
                                contentBytes = pdfBytes,
                            )
                        } finally {
                            runCatching { pdfFile.delete() }
                        }
                    }
                }
                fpPrefs.edit().putString(nb.id, fingerprint).apply()
                uploaded++
            } catch (cancelled: NoteExporter.ExportCancelledException) {
                throw cancelled
            } catch (t: Throwable) {
                t.printStackTrace()
                failed++
                lastErr = t.message
            }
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
    ): RestoreReport {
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
    ): String {
        val settings = GoogleDriveAuthManager.getSettingsSnapshot(context)
        val accessToken = GoogleDriveAuthManager.getValidAccessToken(context)
        val folderCache = HashMap<String, String>()
        val backupFolderId = GoogleDriveApiClient.ensureFolderPath(
            accessToken = accessToken,
            segments = listOf(settings.rootFolderName, "Backups"),
            folderCache = folderCache,
        )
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
    }
}
