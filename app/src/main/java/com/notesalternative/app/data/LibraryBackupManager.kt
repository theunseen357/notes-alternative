package com.notesalternative.app.data

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Portable full-library `.zip` archive exporter and atomic validator/restorer.
 * Bundles SQLite database (after WAL checkpoint), all embedded page images/snips,
 * all imported PDFs, portable app settings (Side Rail pens, editor & UI preferences),
 * custom page templates, and a lightweight JSON manifest.
 */
object LibraryBackupManager {

    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    const val MAX_ROTATING_AUTO_BACKUP_SLOTS = 3
    const val AUTO_BACKUP_MIN_INTERVAL_MS = 45L * 60L * 1000L
    private const val PREFS_AUTO_BACKUP = "notes_alt_auto_backup_prefs"
    private const val KEY_LAST_AUTO_BACKUP_MS = "last_auto_backup_ms"
    private const val AUTO_BACKUP_PREFIX = "auto_backup_"

    private val autoBackupInFlight = AtomicBoolean(false)
    private val autoBackupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "RotatingAutoBackup").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    /**
     * Pure JVM-testable pruning planner for rolling local safety backups: keeps the newest
     * [maxSlots] `.zip` files (by `lastModified` descending, tie-broken by filename descending)
     * and returns all older surplus files that should be pruned.
     */
    fun planRotatingBackupPruning(
        files: List<File>,
        maxSlots: Int = MAX_ROTATING_AUTO_BACKUP_SLOTS,
    ): List<File> {
        val keep = maxSlots.coerceAtLeast(1)
        val sorted = files
            .filter { it.name.startsWith(AUTO_BACKUP_PREFIX) && it.name.endsWith(".zip") }
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
        return if (sorted.size <= keep) emptyList() else sorted.drop(keep)
    }

    fun getRotatingAutoBackupDir(context: Context): File =
        File(context.applicationContext.filesDir, "auto_backups")

    fun listRotatingAutoBackups(context: Context): List<File> {
        val dir = getRotatingAutoBackupDir(context)
        val all = dir.listFiles()?.filter {
            it.isFile && it.name.startsWith(AUTO_BACKUP_PREFIX) && it.name.endsWith(".zip")
        }.orEmpty()
        return all.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
    }

    /**
     * Quietly creates a throttled local full-library safety backup on a low-priority daemon thread,
     * atomically writing a `.tmp` file before renaming and pruning older snapshots to keep at most
     * [MAX_ROTATING_AUTO_BACKUP_SLOTS] (3) rolling recovery points.
     */
    fun enqueueRotatingAutoBackupIfDue(
        context: Context,
        repository: NoteRepository,
        minIntervalMs: Long = AUTO_BACKUP_MIN_INTERVAL_MS,
    ) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_AUTO_BACKUP, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastMs = prefs.getLong(KEY_LAST_AUTO_BACKUP_MS, 0L)
        if (now - lastMs < minIntervalMs && listRotatingAutoBackups(appCtx).isNotEmpty()) {
            return
        }
        if (!autoBackupInFlight.compareAndSet(false, true)) return
        autoBackupExecutor.execute {
            try {
                createRotatingAutoBackupSync(appCtx, repository)
                prefs.edit().putLong(KEY_LAST_AUTO_BACKUP_MS, System.currentTimeMillis()).apply()
            } catch (_: Throwable) {
                // Silent safety net — never interrupt user workflow
            } finally {
                autoBackupInFlight.set(false)
            }
        }
    }

    fun createRotatingAutoBackupSync(
        context: Context,
        repository: NoteRepository,
        maxSlots: Int = MAX_ROTATING_AUTO_BACKUP_SLOTS,
    ): File {
        val appCtx = context.applicationContext
        val dir = getRotatingAutoBackupDir(appCtx).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val tmpFile = File(dir, "$AUTO_BACKUP_PREFIX$stamp.zip.tmp")
        val finalFile = File(dir, "$AUTO_BACKUP_PREFIX$stamp.zip")
        try {
            exportFullBackupToFile(repository, tmpFile, context = appCtx)
            if (finalFile.exists()) finalFile.delete()
            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
            val all = dir.listFiles()?.filter { it.isFile }.orEmpty()
            for (stale in planRotatingBackupPruning(all, maxSlots)) {
                runCatching { stale.delete() }
            }
            return finalFile
        } finally {
            if (tmpFile.exists()) runCatching { tmpFile.delete() }
        }
    }

    data class BackupStats(
        val notebookCount: Int,
        val folderCount: Int,
        val mediaFileCount: Int,
        val settingsRestored: Boolean = false,
        val customTemplateCount: Int = 0,
    )

    fun exportFullBackupToUri(
        context: Context,
        repository: NoteRepository,
        destinationUri: Uri,
    ): BackupStats {
        context.contentResolver.openOutputStream(destinationUri)?.use { rawOut ->
            return exportFullBackupToOutputStream(repository, rawOut, context)
        } ?: throw IllegalStateException("Unable to open backup destination")
    }

    fun exportFullBackupToFile(
        repository: NoteRepository,
        destFile: File,
        context: Context? = null,
    ): BackupStats {
        destFile.parentFile?.mkdirs()
        FileOutputStream(destFile).use { fos ->
            return exportFullBackupToOutputStream(repository, fos, context)
        }
    }

    fun exportFullBackupToOutputStream(
        repository: NoteRepository,
        rawOut: OutputStream,
        context: Context? = null,
    ): BackupStats {
        repository.checkpointForBackup()
        val dbFile = repository.getDatabaseFile()
        if (!dbFile.exists() || dbFile.length() == 0L) {
            throw IllegalStateException("Database file not found")
        }
        val notebooks = repository.listNotebooks(null).size
        val folders = repository.listFolders().size
        var mediaCount = 0
        var customTemplateCount = 0
        var hasSettings = false

        ZipOutputStream(BufferedOutputStream(rawOut)).use { zos ->
            // 1. Manifest
            val manifest = """{"format":"inkcraft-backup","version":2,"createdAt":${System.currentTimeMillis()},"notebooks":$notebooks,"folders":$folders}"""
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifest.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // 2. SQLite database
            writeFileEntry(zos, NoteDatabase.DB_NAME, dbFile)

            // 3. Embedded page images & snips
            repository.imageStorageDir.listFiles()?.forEach { f ->
                if (f.isFile) {
                    writeFileEntry(zos, "images/${f.name}", f)
                    mediaCount++
                }
            }

            // 4. Imported PDF files
            repository.pdfStorageDir.listFiles()?.forEach { f ->
                if (f.isFile) {
                    writeFileEntry(zos, "pdfs/${f.name}", f)
                    mediaCount++
                }
            }

            // 5. Portable App Settings (Side Rail pens, UI & editor preferences — zero OAuth secrets/URIs)
            if (context != null) {
                val portablePrefs = BackupSettingsCodec.collectPortableSettings(context)
                if (portablePrefs.isNotEmpty()) {
                    val jsonBytes = BackupSettingsCodec.serialize(portablePrefs).toByteArray(Charsets.UTF_8)
                    zos.putNextEntry(ZipEntry(BackupSettingsCodec.ENTRY_NAME))
                    zos.write(jsonBytes)
                    zos.closeEntry()
                    hasSettings = true
                }

                // 6. User-imported Custom Page Templates (index.txt + standalone PDF/PNG assets)
                val tplDir = CustomTemplateStore.getStorageDir(context)
                tplDir.listFiles()?.forEach { f ->
                    if (f.isFile) {
                        writeFileEntry(zos, "custom_templates/${f.name}", f)
                        if (f.name != "index.txt") {
                            customTemplateCount++
                        }
                    }
                }
            }
        }

        return BackupStats(
            notebookCount = notebooks,
            folderCount = folders,
            mediaFileCount = mediaCount,
            settingsRestored = hasSettings,
            customTemplateCount = customTemplateCount,
        )
    }

    fun restoreFullBackupFromUri(
        context: Context,
        repository: NoteRepository,
        sourceUri: Uri,
    ): BackupStats {
        context.contentResolver.openInputStream(sourceUri)?.use { rawIn ->
            return restoreFullBackupFromStream(context, repository, rawIn)
        } ?: throw IllegalStateException("Cannot read selected backup file")
    }

    fun restoreFullBackupFromFile(
        context: Context,
        repository: NoteRepository,
        sourceFile: File,
    ): BackupStats {
        FileInputStream(sourceFile).use { rawIn ->
            return restoreFullBackupFromStream(context, repository, rawIn)
        }
    }

    private fun restoreFullBackupFromStream(
        context: Context,
        repository: NoteRepository,
        rawIn: InputStream,
    ): BackupStats {
        val stageDir = File(context.cacheDir, "inkcraft_restore_${System.currentTimeMillis()}")
        stageDir.mkdirs()
        try {
            val stageImages = File(stageDir, "images").apply { mkdirs() }
            val stagePdfs = File(stageDir, "pdfs").apply { mkdirs() }
            val stageTemplates = File(stageDir, "custom_templates").apply { mkdirs() }
            var stagedDb: File? = null
            var stagedSettingsFile: File? = null
            var hasCustomTemplatesInArchive = false
            var mediaCount = 0

            ZipInputStream(BufferedInputStream(rawIn)).use { zis ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (entry.isDirectory) {
                            zis.closeEntry()
                            continue
                        }
                        val name = entry.name
                        // Strict zip-slip defense
                        if (name.contains("..") || name.startsWith("/")) {
                            zis.closeEntry()
                            continue
                        }
                        val targetFile: File? = when {
                            name == NoteDatabase.DB_NAME || name == "inkcraft.db" -> {
                                File(stageDir, NoteDatabase.DB_NAME).also { stagedDb = it }
                            }
                            name.startsWith("images/") -> {
                                val base = File(name).name
                                if (base.isNotEmpty()) {
                                    mediaCount++
                                    File(stageImages, base)
                                } else null
                            }
                            name.startsWith("pdfs/") -> {
                                val base = File(name).name
                                if (base.isNotEmpty()) {
                                    mediaCount++
                                    File(stagePdfs, base)
                                } else null
                            }
                            name == BackupSettingsCodec.ENTRY_NAME -> {
                                File(stageDir, "preferences.json").also { stagedSettingsFile = it }
                            }
                            name.startsWith("custom_templates/") -> {
                                val base = File(name).name
                                if (base.isNotEmpty()) {
                                    hasCustomTemplatesInArchive = true
                                    File(stageTemplates, base)
                                } else null
                            }
                            else -> null
                        }
                        if (targetFile != null) {
                            FileOutputStream(targetFile).use { fos ->
                                while (true) {
                                    val r = zis.read(buf)
                                    if (r <= 0) break
                                    fos.write(buf, 0, r)
                                }
                            }
                        }
                        zis.closeEntry()
                    }
                }

            val dbCandidate = stagedDb
                ?: throw IllegalArgumentException("Invalid backup archive: database missing")
            if (!hasValidSqliteHeader(dbCandidate)) {
                throw IllegalArgumentException("Invalid backup archive: corrupted SQLite database")
            }

            // Atomically swap live database & media inside synchronized repository lock
            repository.replaceAllDataFromStaging(
                stagedDbFile = dbCandidate,
                stagedImagesDir = stageImages,
                stagedPdfsDir = stagePdfs,
            )

            // Restore Custom Page Templates if present in archive
            val restoredTemplateCount = if (hasCustomTemplatesInArchive) {
                CustomTemplateStore.replaceAllFromStaging(context, stageTemplates)
            } else {
                0
            }

            // Restore portable App Settings (Side Rail pens, editor & UI preferences) if present
            var restoredSettings = false
            val settingsCandidate = stagedSettingsFile
            if (settingsCandidate != null && settingsCandidate.exists()) {
                val parsed = runCatching {
                    BackupSettingsCodec.deserialize(settingsCandidate.readText(Charsets.UTF_8))
                }.getOrDefault(emptyMap())
                if (parsed.isNotEmpty()) {
                    restoredSettings = BackupSettingsCodec.applyPortableSettings(context, parsed) > 0
                }
            }

            NotebookThumbnailCache.clearMemoryCache()
            File(context.cacheDir, "thumbs").deleteRecursively()

            val notebooks = repository.listNotebooks(null).size
            val folders = repository.listFolders().size
            return BackupStats(
                notebookCount = notebooks,
                folderCount = folders,
                mediaFileCount = mediaCount,
                settingsRestored = restoredSettings,
                customTemplateCount = restoredTemplateCount,
            )
        } finally {
            stageDir.deleteRecursively()
        }
    }

    fun hasValidSqliteHeader(file: File): Boolean {
        if (!file.exists() || file.length() < SQLITE_HEADER.size) return false
        val header = ByteArray(SQLITE_HEADER.size)
        FileInputStream(file).use { fis ->
            val read = fis.read(header)
            if (read != SQLITE_HEADER.size) return false
        }
        return header.contentEquals(SQLITE_HEADER)
    }

    private fun writeFileEntry(zos: ZipOutputStream, entryName: String, file: File) {
        zos.putNextEntry(ZipEntry(entryName))
        BufferedInputStream(FileInputStream(file)).use { input ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                zos.write(buf, 0, r)
            }
        }
        zos.closeEntry()
    }
}
