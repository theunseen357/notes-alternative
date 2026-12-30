package com.notesalternative.app

import com.notesalternative.app.data.HandwritingOcrEngine
import com.notesalternative.app.data.LibraryBackupManager
import com.notesalternative.app.model.DirtyRegionMath
import com.notesalternative.app.model.PageImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DirtyRegionOcrAndBackupTest {

    @Test
    fun dirtyRegionImageDiffTracksMovedCroppedAddedAndRemovedImages() {
        val imgA = PageImage("a", "p1", "/img/a.png", 100f, 100f, 200f, 150f, 0)
        val imgB = PageImage("b", "p1", "/img/b.png", 600f, 600f, 180f, 120f, 1)

        // Identical image lists -> null dirty bounds, bitmap cache stays warm
        val noChange = DirtyRegionMath.computeImageListDiff(listOf(imgA, imgB), listOf(imgA, imgB))
        assertFalse(noChange.imagesChanged)
        assertFalse(noChange.bitmapCacheInvalidated)
        assertNull(noChange.dirtyBounds)

        // Moving imgA only -> dirty rect unions old + new imgA, bitmap cache STILL stays warm!
        val movedA = imgA.copy(x = 240f, y = 200f)
        val movedDiff = DirtyRegionMath.computeImageListDiff(listOf(imgA, imgB), listOf(movedA, imgB))
        assertTrue(movedDiff.imagesChanged)
        assertFalse(movedDiff.bitmapCacheInvalidated)
        assertNotNull(movedDiff.dirtyBounds)
        assertTrue(movedDiff.dirtyBounds!!.left <= 100f)
        assertTrue(movedDiff.dirtyBounds!!.right >= 440f)
        assertTrue("Unmoved imgB must stay outside dirty bounds", movedDiff.dirtyBounds!!.bottom < 580f)

        // Replacing filePath (crop/rotate) -> invalidates bitmap cache
        val croppedA = imgA.copy(filePath = "/img/a_crop.png")
        val cropDiff = DirtyRegionMath.computeImageListDiff(listOf(imgA), listOf(croppedA))
        assertTrue(cropDiff.imagesChanged)
        assertTrue(cropDiff.bitmapCacheInvalidated)

        // Viewport dirty area threshold: small region uses dirty redraw, > 55% falls back to full
        assertTrue(DirtyRegionMath.shouldUseDirtyRegionRedraw(400f, 400f, 1754, 2480))
        assertFalse(DirtyRegionMath.shouldUseDirtyRegionRedraw(1600f, 2200f, 1754, 2480))
    }

    @Test
    fun ocrFuzzySearchHandlesTranspositionsPrefixesAndHebrewVisualConfusables() {
        // 1. Adjacent transposition counts as 1 edit (Damerau-Levenshtein)
        assertTrue(HandwritingOcrEngine.isWithinEditDistanceOne("algorithm", "algrithm"))
        assertTrue(HandwritingOcrEngine.isWithinEditDistanceOne("test", "tset"))
        val heWord = "\u05D1\u05D3\u05D9\u05E7\u05D4" // bedika
        val heSwapped = "\u05D1\u05D3\u05E7\u05D9\u05D4" // adjacent swap of yod & qof
        assertTrue(HandwritingOcrEngine.isWithinEditDistanceOne(heWord, heSwapped))

        val swappedLine = HandwritingOcrEngine.IndexedOcrLine(
            left = 0.2f, top = 0.1f, right = 0.5f, bottom = 0.15f,
            candidates = listOf(heSwapped),
        )
        assertNotNull(HandwritingOcrEngine.matchIndexedLines(listOf(swappedLine), heWord))

        // 2. Prefix fuzzy matching rescues partial-word queries (even with 1 typo in prefix)
        val longEnLine = HandwritingOcrEngine.IndexedOcrLine(
            left = 0.1f, top = 0.2f, right = 0.5f, bottom = 0.25f,
            candidates = listOf("integrals"),
        )
        assertNotNull(HandwritingOcrEngine.matchIndexedLines(listOf(longEnLine), "integ"))
        assertNotNull(HandwritingOcrEngine.matchIndexedLines(listOf(longEnLine), "intge"))

        // 3. Controlled Hebrew visual-confusable match: dalet->resh + bet->kaf in 5-letter word
        val heConfused = "\u05DB\u05E8\u05D9\u05E7\u05D4" // kaf+resh instead of bet+dalet
        val confusableLine = HandwritingOcrEngine.IndexedOcrLine(
            left = 0.3f, top = 0.3f, right = 0.6f, bottom = 0.35f,
            candidates = listOf(heConfused),
        )
        assertNotNull(HandwritingOcrEngine.matchIndexedLines(listOf(confusableLine), heWord))

        // Unrelated Hebrew word must still return null (zero false positives)
        val unrelatedHe = "\u05E9\u05DC\u05D5\u05DD" // shalom
        assertNull(HandwritingOcrEngine.matchIndexedLines(listOf(confusableLine), unrelatedHe))
    }

    @Test
    fun rotatingAutoBackupPlannerKeepsThreeNewestSlotsOnly() {
        val dir = createTempDir("rotating_backup_test")
        try {
            val f1 = File(dir, "auto_backup_20261201_100000.zip").apply { writeText("1"); setLastModified(1000L) }
            val f2 = File(dir, "auto_backup_20261202_100000.zip").apply { writeText("2"); setLastModified(2000L) }
            val f3 = File(dir, "auto_backup_20261203_100000.zip").apply { writeText("3"); setLastModified(3000L) }
            val f4 = File(dir, "auto_backup_20261204_100000.zip").apply { writeText("4"); setLastModified(4000L) }
            val f5 = File(dir, "auto_backup_20261205_100000.zip").apply { writeText("5"); setLastModified(5000L) }
            val manual = File(dir, "manual_backup.zip").apply { writeText("m"); setLastModified(500L) }

            val toPrune = LibraryBackupManager.planRotatingBackupPruning(
                listOf(f1, f2, f3, f4, f5, manual),
                maxSlots = 3,
            )
            assertEquals(listOf(f2, f1), toPrune)
            assertFalse("Non-auto backup files must never be pruned", manual in toPrune)
        } finally {
            dir.deleteRecursively()
        }
    }
}
