package com.notesalternative.app

import com.notesalternative.app.model.AppStorageSummary
import com.notesalternative.app.model.CompactResult
import com.notesalternative.app.model.NotebookStorageItem
import com.notesalternative.app.model.StorageStatsFormatter
import org.junit.Assert.assertEquals
import org.junit.Test

class StorageStatsModelTest {

    @Test
    fun formatsBytesCleanlyAcrossAllUnits() {
        assertEquals("0 B", StorageStatsFormatter.formatBytes(-50L))
        assertEquals("512 B", StorageStatsFormatter.formatBytes(512L))
        assertEquals("2.5 KB", StorageStatsFormatter.formatBytes(2560L))
        assertEquals("12.5 MB", StorageStatsFormatter.formatBytes((12.5 * 1024 * 1024).toLong()))
        assertEquals("1.50 GB", StorageStatsFormatter.formatBytes((1.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun computesDeviceUsedPercentSafely() {
        assertEquals(0, StorageStatsFormatter.computeUsedPercent(100L, 0L))
        assertEquals(75, StorageStatsFormatter.computeUsedPercent(25L, 100L))
        assertEquals(0, StorageStatsFormatter.computeUsedPercent(150L, 100L))
        assertEquals(100, StorageStatsFormatter.computeUsedPercent(-10L, 100L))
    }

    @Test
    fun sortsNotebooksLargestFirstWithDeterministicTieBreakers() {
        val small = NotebookStorageItem("1", "Notes", "Home", 3, 1000L, 0L, 0L, false)
        val medium = NotebookStorageItem("2", "Circuits", "EE", 10, 5000L, 2000L, 0L, false)
        val hugePdf = NotebookStorageItem("3", "Calculus", "Math", 120, 40000L, 0L, 500000L, false)
        val tieMorePages = NotebookStorageItem("4", "Alpha", "Home", 8, 1000L, 0L, 0L, false)

        val sorted = StorageStatsFormatter.sortNotebooksBySizeDesc(
            listOf(small, medium, hugePdf, tieMorePages),
        )
        assertEquals(listOf("3", "2", "4", "1"), sorted.map { it.notebookId })
    }

    @Test
    fun computesSummaryAndCompactTotalsAccurately() {
        val summary = AppStorageSummary(
            deviceTotalBytes = 64_000_000_000L,
            deviceFreeBytes = 16_000_000_000L,
            databaseBytes = 10_000_000L,
            walAndShmBytes = 2_000_000L,
            imagesBytes = 5_000_000L,
            pdfsBytes = 20_000_000L,
            thumbCacheBytes = 3_000_000L,
            tempCacheBytes = 500_000L,
            orphanImageCount = 2,
            orphanImageBytes = 400_000L,
            trashedItemCount = 1,
            trashedNotebookBytes = 1_500_000L,
            notebooks = emptyList(),
        )
        assertEquals(12_000_000L, summary.totalDbBytes)
        assertEquals(3_500_000L, summary.totalCacheBytes)
        assertEquals(40_500_000L, summary.totalAppBytes)

        val compact = CompactResult(
            dbBeforeBytes = 12_000_000L,
            dbAfterBytes = 8_500_000L,
            orphanFilesRemoved = 2,
            orphanBytesReclaimed = 400_000L,
        )
        assertEquals(3_500_000L, compact.dbReclaimedBytes)
        assertEquals(3_900_000L, compact.totalReclaimedBytes)

        val noShrink = CompactResult(
            dbBeforeBytes = 1_000L,
            dbAfterBytes = 1_200L,
            orphanFilesRemoved = 0,
            orphanBytesReclaimed = 0L,
        )
        assertEquals(0L, noShrink.dbReclaimedBytes)
        assertEquals(0L, noShrink.totalReclaimedBytes)
    }
}
