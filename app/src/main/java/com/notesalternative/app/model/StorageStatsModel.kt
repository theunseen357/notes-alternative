package com.notesalternative.app.model

import java.util.Locale

data class NotebookStorageItem(
    val notebookId: String,
    val title: String,
    val folderPath: String,
    val pageCount: Int,
    val inkBytes: Long,
    val imageBytes: Long,
    val pdfBytes: Long,
    val isTrashed: Boolean,
) {
    val totalBytes: Long
        get() = inkBytes + imageBytes + pdfBytes
}

data class AppStorageSummary(
    val deviceTotalBytes: Long,
    val deviceFreeBytes: Long,
    val databaseBytes: Long,
    val walAndShmBytes: Long,
    val imagesBytes: Long,
    val pdfsBytes: Long,
    val thumbCacheBytes: Long,
    val tempCacheBytes: Long,
    val orphanImageCount: Int,
    val orphanImageBytes: Long,
    val trashedItemCount: Int,
    val trashedNotebookBytes: Long,
    val notebooks: List<NotebookStorageItem>,
) {
    val totalDbBytes: Long
        get() = databaseBytes + walAndShmBytes

    val totalCacheBytes: Long
        get() = thumbCacheBytes + tempCacheBytes

    val totalAppBytes: Long
        get() = totalDbBytes + imagesBytes + pdfsBytes + totalCacheBytes
}

data class CompactResult(
    val dbBeforeBytes: Long,
    val dbAfterBytes: Long,
    val orphanFilesRemoved: Int,
    val orphanBytesReclaimed: Long,
) {
    val dbReclaimedBytes: Long
        get() = (dbBeforeBytes - dbAfterBytes).coerceAtLeast(0L)

    val totalReclaimedBytes: Long
        get() = dbReclaimedBytes + orphanBytesReclaimed
}

object StorageStatsFormatter {

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun computeUsedPercent(freeBytes: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L) return 0
        val clampedFree = freeBytes.coerceIn(0L, totalBytes)
        val used = totalBytes - clampedFree
        return ((used * 100.0) / totalBytes.toDouble()).toInt().coerceIn(0, 100)
    }

    fun sortNotebooksBySizeDesc(items: List<NotebookStorageItem>): List<NotebookStorageItem> {
        return items.sortedWith(
            compareByDescending<NotebookStorageItem> { it.totalBytes }
                .thenByDescending { it.pageCount }
                .thenBy { it.title.lowercase(Locale.US) },
        )
    }
}
