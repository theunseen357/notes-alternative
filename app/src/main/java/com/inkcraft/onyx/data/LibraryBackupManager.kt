package com.inkcraft.onyx.data

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Portable full-library `.zip` archive exporter and atomic validator/restorer.
 * Bundles SQLite database (after WAL checkpoint), all embedded page images/snips,
 * all imported PDFs, and a lightweight JSON manifest.
 */
object LibraryBackupManager {

    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    data class BackupStats(
        val notebookCount: Int,
        val folderCount: Int,
        val mediaFileCount: Int,
    )

    fun exportFullBackupToUri(
        context: Context,
        repository: NoteRepository,
        destinationUri: Uri,
    ): BackupStats {
        context.contentResolver.openOutputStream(destinationUri)?.use { rawOut ->
            return exportFullBackupToOutputStream(repository, rawOut)
        } ?: throw IllegalStateException("Unable to open backup destination")
    }

    fun exportFullBackupToFile(
        repository: NoteRepository,
        destFile: File,
    ): BackupStats {
        destFile.parentFile?.mkdirs()
        FileOutputStream(destFile).use { fos ->
            return exportFullBackupToOutputStream(repository, fos)
        }
    }

    fun exportFullBackupToOutputStream(
        repository: NoteRepository,
        rawOut: OutputStream,
    ): BackupStats {
        repository.checkpointForBackup()
        val dbFile = repository.getDatabaseFile()
        if (!dbFile.exists() || dbFile.length() == 0L) {
            throw IllegalStateException("Database file not found")
        }
        val notebooks = repository.listNotebooks(null).size
        val folders = repository.listFolders().size
        var mediaCount = 0

        ZipOutputStream(BufferedOutputStream(rawOut)).use { zos ->
            // 1. Manifest
            val manifest = """{"format":"inkcraft-backup","version":1,"createdAt":${System.currentTimeMillis()},"notebooks":$notebooks,"folders":$folders}"""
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
        }

        return BackupStats(notebooks, folders, mediaCount)
    }

    fun restoreFullBackupFromUri(
        context: Context,
        repository: NoteRepository,
        sourceUri: Uri,
    ): BackupStats {
        val stageDir = File(context.cacheDir, "inkcraft_restore_${System.currentTimeMillis()}")
        stageDir.mkdirs()
        try {
            val stageImages = File(stageDir, "images").apply { mkdirs() }
            val stagePdfs = File(stageDir, "pdfs").apply { mkdirs() }
            var stagedDb: File? = null
            var mediaCount = 0

            context.contentResolver.openInputStream(sourceUri)?.use { rawIn ->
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
            } ?: throw IllegalStateException("Cannot read selected backup file")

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
            NotebookThumbnailCache.clearMemoryCache()
            File(context.cacheDir, "thumbs").deleteRecursively()

            val notebooks = repository.listNotebooks(null).size
            val folders = repository.listFolders().size
            return BackupStats(notebooks, folders, mediaCount)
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
