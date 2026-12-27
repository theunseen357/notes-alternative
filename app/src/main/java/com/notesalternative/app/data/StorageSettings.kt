package com.notesalternative.app.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.URLDecoder

/**
 * Persists user-selected default storage locations using Android's Storage Access Framework (SAF):
 *  1) Default Notebook Save Folder (auto-syncs portable `.notesalt` notebook backups + restores `.notesalt` & legacy `.inkcraft`).
 *  2) Default PDF Export Folder (1-tap direct PDF export + optional auto-export on save).
 */
object StorageSettings {

    private const val PREFS_NAME = "inkcraft_storage_prefs"
    private const val SYNC_INDEX_PREFS_NAME = "notes_alt_sync_index_prefs"
    private const val KEY_NOTEBOOK_FOLDER_URI = "notebook_folder_uri"
    private const val KEY_PDF_EXPORT_FOLDER_URI = "pdf_export_folder_uri"
    private const val KEY_BACKUP_FOLDER_URI = "backup_folder_uri"
    private const val KEY_AUTO_EXPORT_PDF = "auto_export_pdf_on_save"
    private const val KEY_UPLOAD_ZIP_BACKUP_TO_DRIVE = "upload_zip_backup_to_drive"
    const val DEFAULT_PUBLIC_PDF_ROOT = "Documents/Notes Alternative"
    const val DEFAULT_PUBLIC_PDF_LABEL = "Documents / Notes Alternative"
    const val DEFAULT_PUBLIC_BACKUP_SUBFOLDER = "Backups"
    const val DEFAULT_PUBLIC_BACKUP_LABEL = "Documents / Notes Alternative / Backups"

    data class TreeArchiveEntry(
        val subfolderName: String?,
        val fileName: String,
        val docUri: Uri,
    )

    data class StorageFolderDisplay(
        val isCustom: Boolean,
        val badgeText: String,
        val folderName: String,
        val fullPath: String,
    )

    fun getNotebookFolderUri(context: Context): Uri? {
        val raw = prefs(context).getString(KEY_NOTEBOOK_FOLDER_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        return if (hasPersistedWriteAccess(context, uri)) uri else null
    }

    fun getNotebookFolderUriRaw(context: Context): String? {
        return prefs(context).getString(KEY_NOTEBOOK_FOLDER_URI, null)
    }

    fun setNotebookFolderUri(context: Context, treeUri: Uri?) {
        if (treeUri != null) {
            persistTreePermission(context, treeUri)
            prefs(context).edit().putString(KEY_NOTEBOOK_FOLDER_URI, treeUri.toString()).apply()
        } else {
            prefs(context).edit().remove(KEY_NOTEBOOK_FOLDER_URI).apply()
        }
    }

    fun getPdfExportFolderUri(context: Context): Uri? {
        val raw = prefs(context).getString(KEY_PDF_EXPORT_FOLDER_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        return if (hasPersistedWriteAccess(context, uri)) uri else null
    }

    fun getPdfExportFolderUriRaw(context: Context): String? {
        return prefs(context).getString(KEY_PDF_EXPORT_FOLDER_URI, null)
    }

    fun setPdfExportFolderUri(context: Context, treeUri: Uri?) {
        if (treeUri != null) {
            persistTreePermission(context, treeUri)
            prefs(context).edit().putString(KEY_PDF_EXPORT_FOLDER_URI, treeUri.toString()).apply()
        } else {
            prefs(context).edit().remove(KEY_PDF_EXPORT_FOLDER_URI).apply()
        }
    }

    fun isAutoExportPdfEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_AUTO_EXPORT_PDF, false)
    }

    fun setAutoExportPdfEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_EXPORT_PDF, enabled).apply()
    }

    fun getBackupFolderUri(context: Context): Uri? {
        val raw = prefs(context).getString(KEY_BACKUP_FOLDER_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        return if (hasPersistedWriteAccess(context, uri)) uri else null
    }

    fun setBackupFolderUri(context: Context, treeUri: Uri?) {
        if (treeUri != null) {
            persistTreePermission(context, treeUri)
            prefs(context).edit().putString(KEY_BACKUP_FOLDER_URI, treeUri.toString()).apply()
        } else {
            prefs(context).edit().remove(KEY_BACKUP_FOLDER_URI).apply()
        }
    }

    fun isUploadZipBackupToDriveEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_UPLOAD_ZIP_BACKUP_TO_DRIVE, true)
    }

    fun setUploadZipBackupToDriveEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_UPLOAD_ZIP_BACKUP_TO_DRIVE, enabled).apply()
    }

    fun getBackupFolderLabel(context: Context): String {
        val uri = getBackupFolderUri(context) ?: return "$DEFAULT_PUBLIC_BACKUP_LABEL (Default)"
        return formatTreeUriForDisplay(uri.toString())
    }

    fun getBackupFolderDisplay(context: Context): StorageFolderDisplay {
        val uri = getBackupFolderUri(context)
        return parseTreeUriForCard(
            uriString = uri?.toString(),
            defaultFolderName = DEFAULT_PUBLIC_BACKUP_SUBFOLDER,
            defaultFullPath = "Internal Storage \u203A Documents \u203A Notes Alternative \u203A Backups",
            resolvedDisplayName = uri?.let { queryTreeRootDisplayName(context, it) },
        )
    }

    fun buildDefaultBackupRelativePath(): String =
        buildDefaultPdfRelativePath(DEFAULT_PUBLIC_BACKUP_SUBFOLDER)

    fun writeZipBackupToDefaultPublicFolder(
        context: Context,
        fileName: String,
        writer: (OutputStream) -> Unit,
    ): String {
        return writeFileInDefaultPublicPdfFolder(
            context = context,
            subfolderName = DEFAULT_PUBLIC_BACKUP_SUBFOLDER,
            fileName = fileName,
            mimeType = "application/zip",
            writer = writer,
        )
    }

    fun getNotebookFolderLabel(context: Context): String {
        val uri = getNotebookFolderUri(context) ?: return "App Storage (Default)"
        return formatTreeUriForDisplay(uri.toString())
    }

    fun getPdfExportFolderLabel(context: Context): String {
        val uri = getPdfExportFolderUri(context) ?: return "$DEFAULT_PUBLIC_PDF_LABEL (Default)"
        return formatTreeUriForDisplay(uri.toString())
    }

    fun getNotebookFolderDisplay(context: Context): StorageFolderDisplay {
        val uri = getNotebookFolderUri(context)
        return parseTreeUriForCard(
            uriString = uri?.toString(),
            defaultFolderName = "App Internal Storage",
            defaultFullPath = "Private app storage — tap Change to sync .notesalt files to a folder",
            resolvedDisplayName = uri?.let { queryTreeRootDisplayName(context, it) },
        )
    }

    fun getPdfExportFolderDisplay(context: Context): StorageFolderDisplay {
        val uri = getPdfExportFolderUri(context)
        return parseTreeUriForCard(
            uriString = uri?.toString(),
            defaultFolderName = "Notes Alternative",
            defaultFullPath = "Internal Storage \u203A Documents \u203A Notes Alternative",
            resolvedDisplayName = uri?.let { queryTreeRootDisplayName(context, it) },
        )
    }

    private fun queryTreeRootDisplayName(context: Context, treeUri: Uri): String? {
        return runCatching {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            context.contentResolver.query(docUri, projection, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }

    /**
     * Pure Kotlin formatter producing a clear, high-contrast folder card display (leaf folder name,
     * Custom/Default badge, and clean multi-segment breadcrumb path using ` › ` separators).
     */
    fun parseTreeUriForCard(
        uriString: String?,
        defaultFolderName: String,
        defaultFullPath: String,
        resolvedDisplayName: String? = null,
    ): StorageFolderDisplay {
        if (uriString.isNullOrBlank()) {
            return StorageFolderDisplay(
                isCustom = false,
                badgeText = "Default",
                folderName = defaultFolderName,
                fullPath = defaultFullPath,
            )
        }
        val decoded = runCatching { URLDecoder.decode(uriString, "UTF-8") }.getOrDefault(uriString)
        val treeMarker = "/tree/"
        val idx = decoded.indexOf(treeMarker)
        if (idx < 0) {
            val leaf = resolvedDisplayName?.takeIf { it.isNotBlank() }
                ?: decoded.substringAfterLast('/').ifBlank { "Selected Folder" }
            return StorageFolderDisplay(
                isCustom = true,
                badgeText = "Custom",
                folderName = leaf,
                fullPath = decoded,
            )
        }
        var tail = decoded.substring(idx + treeMarker.length)
        val docMarker = "/document/"
        val docIdx = tail.indexOf(docMarker)
        if (docIdx >= 0) {
            tail = tail.substring(0, docIdx)
        }
        val colonIdx = tail.indexOf(':')
        if (colonIdx < 0) {
            val leaf = resolvedDisplayName?.takeIf { it.isNotBlank() }
                ?: tail.trim('/').substringAfterLast('/').ifBlank { "Selected Folder" }
            return StorageFolderDisplay(
                isCustom = true,
                badgeText = "Custom",
                folderName = leaf,
                fullPath = tail.trim('/').ifBlank { leaf },
            )
        }
        val volume = tail.substring(0, colonIdx)
        val segments = tail.substring(colonIdx + 1)
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val rootLabel = if (volume.equals("primary", ignoreCase = true)) {
            "Internal Storage"
        } else {
            "External ($volume)"
        }

        if (segments.isEmpty()) {
            val leaf = resolvedDisplayName?.takeIf { it.isNotBlank() } ?: "$rootLabel (Root)"
            return StorageFolderDisplay(
                isCustom = true,
                badgeText = "Custom",
                folderName = leaf,
                fullPath = rootLabel,
            )
        }

        val leaf = segments.last()
        val breadcrumb = (listOf(rootLabel) + segments).joinToString(" \u203A ")
        return StorageFolderDisplay(
            isCustom = true,
            badgeText = "Custom",
            folderName = leaf,
            fullPath = breadcrumb,
        )
    }

    /**
     * Pure Kotlin builder for the folder-mirrored MediaStore `RELATIVE_PATH` used when saving
     * PDFs locally without a custom SAF folder (supports nested paths like
     * `Documents/Notes Alternative/School/Year 1/Calculus 2/`).
     */
    fun buildDefaultPdfRelativePath(subfolderPath: String?): String {
        val cleanSub = NotebookArchiveCodec.cleanFolderPath(subfolderPath)
        return if (cleanSub.isNullOrBlank()) {
            "$DEFAULT_PUBLIC_PDF_ROOT/"
        } else {
            "$DEFAULT_PUBLIC_PDF_ROOT/$cleanSub/"
        }
    }

    /**
     * Writes or overwrites a PDF cleanly inside the user-visible public folder
     * `Documents/Notes Alternative/<subfolderPath>/<fileName>` (mirroring nested notebook folders).
     * Uses Android MediaStore on API 29+ (zero runtime permissions required) and public Documents on API 26–28.
     */
    fun writeFileInDefaultPublicPdfFolder(
        context: Context,
        subfolderName: String?,
        fileName: String,
        mimeType: String = "application/pdf",
        writer: (OutputStream) -> Unit,
    ): String {
        val cleanSub = NotebookArchiveCodec.cleanFolderPath(subfolderName)
        val displayRelPath = if (cleanSub != null) "$cleanSub/$fileName" else fileName

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relPath = buildDefaultPdfRelativePath(cleanSub)
            val collection = MediaStore.Files.getContentUri("external")

            // Remove any previous copy owned by this app at the exact same relative path & filename
            findMediaStoreFileUri(context, collection, relPath, fileName)?.let { oldUri ->
                runCatching { resolver.delete(oldUri, null, null) }
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create $fileName in $relPath")
            try {
                val outStream = resolver.openOutputStream(itemUri, "w")
                    ?: resolver.openOutputStream(itemUri)
                    ?: throw IllegalStateException("Could not open output stream for $fileName")
                outStream.use { out ->
                    writer(out)
                    out.flush()
                }
                resolver.update(
                    itemUri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
            return displayRelPath
        }

        // Legacy API 26–28 fallback
        val baseDocs = runCatching {
            @Suppress("DEPRECATION")
            val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            val dir = File(pub, "Notes Alternative").apply { mkdirs() }
            if (dir.canWrite()) dir else null
        }.getOrNull() ?: File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir,
            "Notes Alternative",
        )
        val targetDir = if (cleanSub != null) File(baseDocs, cleanSub) else baseDocs
        targetDir.mkdirs()
        val destFile = File(targetDir, fileName)
        FileOutputStream(destFile).use { out ->
            writer(out)
            out.flush()
        }
        return displayRelPath
    }

    fun deleteFileInDefaultPublicPdfFolder(
        context: Context,
        subfolderName: String?,
        fileName: String,
    ) {
        val cleanSub = NotebookArchiveCodec.cleanFolderPath(subfolderName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPath = buildDefaultPdfRelativePath(cleanSub)
            val collection = MediaStore.Files.getContentUri("external")
            findMediaStoreFileUri(context, collection, relPath, fileName)?.let { uri ->
                runCatching { context.contentResolver.delete(uri, null, null) }
            }
            return
        }
        val baseDocs = runCatching {
            @Suppress("DEPRECATION")
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "Notes Alternative")
        }.getOrNull() ?: return
        val dir = if (cleanSub != null) File(baseDocs, cleanSub) else baseDocs
        runCatching { File(dir, fileName).delete() }
    }

    private fun findMediaStoreFileUri(
        context: Context,
        collection: Uri,
        relPath: String,
        displayName: String,
    ): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
        val args = arrayOf(relPath, displayName)
        return runCatching {
            context.contentResolver.query(collection, projection, selection, args, null)?.use { c ->
                if (c.moveToFirst()) {
                    val id = c.getLong(0)
                    Uri.withAppendedPath(collection, id.toString())
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    /**
     * Pure Kotlin formatter converting a SAF tree URI into a clean readable folder path.
     */
    fun formatTreeUriForDisplay(uriString: String?): String {
        if (uriString.isNullOrBlank()) return "App Storage (Default)"
        val decoded = runCatching { URLDecoder.decode(uriString, "UTF-8") }.getOrDefault(uriString)
        val treeMarker = "/tree/"
        val idx = decoded.indexOf(treeMarker)
        if (idx < 0) return decoded
        var tail = decoded.substring(idx + treeMarker.length)
        val docMarker = "/document/"
        val docIdx = tail.indexOf(docMarker)
        if (docIdx >= 0) {
            tail = tail.substring(0, docIdx)
        }
        val colonIdx = tail.indexOf(':')
        if (colonIdx < 0) return tail.ifBlank { "Selected Folder" }
        val volume = tail.substring(0, colonIdx)
        val relPath = tail.substring(colonIdx + 1).trim('/')
        return when {
            volume.equals("primary", ignoreCase = true) && relPath.isEmpty() -> "Internal Storage (Root)"
            volume.equals("primary", ignoreCase = true) -> "Internal Storage / $relPath"
            relPath.isEmpty() -> "External ($volume)"
            else -> "External ($volume) / $relPath"
        }
    }

    fun hasPersistedWriteAccess(context: Context, treeUri: Uri): Boolean {
        val target = treeUri.toString()
        return runCatching {
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri.toString() == target && perm.isReadPermission && perm.isWritePermission
            }
        }.getOrDefault(false)
    }

    private fun persistTreePermission(context: Context, treeUri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
    }

    /**
     * Creates or overwrites a file inside a SAF tree URI cleanly without creating duplicate "(1)" copies.
     */
    fun writeFileInTree(
        context: Context,
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit,
    ): Uri {
        return writeFileInSubfolder(context, treeUri, null, fileName, mimeType, writer)
    }

    /**
     * Creates or overwrites a file inside an optional (possibly multi-level slash-separated)
     * subfolder path of a SAF tree URI. Creates nested subfolders automatically as needed.
     */
    fun writeFileInSubfolder(
        context: Context,
        treeUri: Uri,
        subfolderName: String?,
        fileName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val segments = NotebookArchiveCodec.cleanFolderPath(subfolderName)
            ?.split('/')
            ?.filter { it.isNotBlank() }
            .orEmpty()
        var parentDocId = rootDocId
        for (seg in segments) {
            parentDocId = findOrCreateSubfolderDocId(context, treeUri, parentDocId, seg)
        }
        val existingUri = findChildDocumentInParent(context, treeUri, parentDocId, fileName)
        val targetUri = existingUri ?: run {
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            DocumentsContract.createDocument(resolver, parentDocUri, mimeType, fileName)
                ?: throw IllegalStateException("Could not create $fileName in selected folder")
        }
        val outStream = resolver.openOutputStream(targetUri, "wt")
            ?: resolver.openOutputStream(targetUri)
            ?: throw IllegalStateException("Could not open output stream for $fileName")
        outStream.use { out ->
            writer(out)
            out.flush()
        }
        return targetUri
    }

    fun findSubfolderDocId(context: Context, treeUri: Uri, parentDocId: String, folderName: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        return runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR &&
                        name.equals(folderName, ignoreCase = true)
                    ) {
                        return@use docId
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun findOrCreateSubfolderDocId(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        folderName: String,
    ): String {
        findSubfolderDocId(context, treeUri, parentDocId, folderName)?.let { return it }
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(
            context.contentResolver,
            parentDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            folderName,
        ) ?: throw IllegalStateException("Could not create folder $folderName")
        return DocumentsContract.getDocumentId(created)
    }

    private fun findChildDocumentInParent(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        displayName: String,
    ): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        return runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (name.equals(displayName, ignoreCase = true)) {
                        return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    }
                }
                null
            }
        }.getOrNull()
    }

    fun deleteFileInSubfolder(
        context: Context,
        treeUri: Uri,
        subfolderName: String?,
        fileName: String,
    ) {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return
        val segments = NotebookArchiveCodec.cleanFolderPath(subfolderName)
            ?.split('/')
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val traversedDirIds = mutableListOf<String>()
        var parentDocId = rootDocId
        for (seg in segments) {
            val nextId = findSubfolderDocId(context, treeUri, parentDocId, seg) ?: return
            traversedDirIds += nextId
            parentDocId = nextId
        }
        val childUri = findChildDocumentInParent(context, treeUri, parentDocId, fileName) ?: return
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, childUri) }
        // Clean up empty nested subfolders bottom-up
        for (dirId in traversedDirIds.asReversed()) {
            deleteSubfolderIfEmpty(context, treeUri, dirId)
        }
    }

    private fun deleteSubfolderIfEmpty(context: Context, treeUri: Uri, dirDocId: String) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val hasChildren = runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                c.moveToFirst()
            } ?: true
        }.getOrDefault(true)
        if (!hasChildren) {
            val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, dirDocId)
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, dirUri) }
        }
    }

    fun findChildDocument(context: Context, treeUri: Uri, displayName: String): Uri? {
        return listFilesInTree(context, treeUri, null)
            .firstOrNull { it.first.equals(displayName, ignoreCase = true) }
            ?.second
    }

    fun listFilesInTree(
        context: Context,
        treeUri: Uri,
        requiredSuffix: String?,
    ): List<Pair<String, Uri>> {
        val suffixes = if (requiredSuffix != null) listOf(requiredSuffix) else emptyList()
        return listFilesInTree(context, treeUri, suffixes)
    }

    fun listFilesInTree(
        context: Context,
        treeUri: Uri,
        requiredSuffixes: Collection<String>,
    ): List<Pair<String, Uri>> {
        val out = mutableListOf<Pair<String, Uri>>()
        val parentDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return out
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (requiredSuffixes.isNotEmpty() &&
                        requiredSuffixes.none { suffix -> name.endsWith(suffix, ignoreCase = true) }
                    ) {
                        continue
                    }
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out += name to docUri
                }
            }
        }
        return out
    }

    /**
     * Recursively lists matching files in the root of [treeUri] and inside its subfolders (up to depth 2).
     */
    fun listFilesRecursiveInTree(
        context: Context,
        treeUri: Uri,
        requiredSuffixes: Collection<String>,
    ): List<TreeArchiveEntry> {
        val out = mutableListOf<TreeArchiveEntry>()
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return out
        collectFilesRecursive(context, treeUri, rootDocId, null, requiredSuffixes, 0, out)
        return out
    }

    private fun collectFilesRecursive(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        currentSubfolder: String?,
        requiredSuffixes: Collection<String>,
        depth: Int,
        out: MutableList<TreeArchiveEntry>,
    ) {
        if (depth > 8) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val subDirs = mutableListOf<Pair<String, String>>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (!name.startsWith(".")) {
                            subDirs += docId to name
                        }
                        continue
                    }
                    if (requiredSuffixes.isNotEmpty() &&
                        requiredSuffixes.none { suffix -> name.endsWith(suffix, ignoreCase = true) }
                    ) {
                        continue
                    }
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out += TreeArchiveEntry(currentSubfolder, name, docUri)
                }
            }
        }
        for ((subDocId, subName) in subDirs) {
            val nextFolder = if (currentSubfolder.isNullOrBlank()) subName else "$currentSubfolder/$subName"
            collectFilesRecursive(context, treeUri, subDocId, nextFolder, requiredSuffixes, depth + 1, out)
        }
    }

    fun deleteFilesMatchingSuffixInTree(
        context: Context,
        treeUri: Uri,
        suffix: String,
    ) {
        deleteFilesMatchingSuffixesInTree(context, treeUri, listOf(suffix))
    }

    fun deleteFilesMatchingSuffixesInTree(
        context: Context,
        treeUri: Uri,
        suffixes: Collection<String>,
    ) {
        val matches = listFilesRecursiveInTree(context, treeUri, suffixes)
        for (entry in matches) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, entry.docUri) }
        }
    }

    // ---- Synced Notebook Location Index (maps notebookId -> (subfolderName, fileName)) ----

    fun getSyncedNotebookLocation(context: Context, notebookId: String): Pair<String?, String>? {
        val raw = syncIndexPrefs(context).getString(notebookId, null) ?: return null
        val sep = raw.indexOf('\n')
        if (sep < 0) return null to raw
        val folder = raw.substring(0, sep).takeIf { it.isNotEmpty() }
        val file = raw.substring(sep + 1)
        return if (file.isBlank()) null else (folder to file)
    }

    fun setSyncedNotebookLocation(
        context: Context,
        notebookId: String,
        subfolderName: String?,
        fileName: String,
    ) {
        val encoded = "${subfolderName.orEmpty()}\n$fileName"
        syncIndexPrefs(context).edit().putString(notebookId, encoded).apply()
    }

    fun clearSyncedNotebookLocation(context: Context, notebookId: String) {
        syncIndexPrefs(context).edit().remove(notebookId).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun syncIndexPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(SYNC_INDEX_PREFS_NAME, Context.MODE_PRIVATE)
}
