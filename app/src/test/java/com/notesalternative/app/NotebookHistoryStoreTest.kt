package com.notesalternative.app

import com.notesalternative.app.data.NotebookHistoryStore
import com.notesalternative.app.data.ShapeCodec
import com.notesalternative.app.model.PageHistory
import com.notesalternative.app.pen.data.ShapeFactory
import com.notesalternative.app.pen.shape.Shape
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.data.TouchPointList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NotebookHistoryStoreTest {

    private fun makeStroke(id: Int, pointCount: Int = 24, yOffset: Float = 0f): Shape {
        val pts = TouchPointList()
        for (i in 0 until pointCount) {
            val tp = TouchPoint(
                100f + id * 3.5f + i * 6.2f,
                yOffset + 200f + (id % 19) * 40f + i * 1.8f,
                0.45f + (i % 5) * 0.05f,
                1.0f,
                1_700_000_000_000L + id * 100L + i,
            )
            pts.add(tp)
        }
        return ShapeFactory.createShape(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
            .setShapeType(ShapeFactory.SHAPE_PENCIL_SCRIBBLE)
            .setStrokeColor(0xFF000000.toInt())
            .setStrokeWidth(4.0f)
            .setTouchPointList(pts)
    }

    private fun shiftY(s: Shape, dy: Float): Shape {
        val out = TouchPointList()
        for (p in s.touchPointList.points) {
            out.add(TouchPoint(p.x, p.y + dy, p.pressure, p.size, p.timestamp))
        }
        return ShapeFactory.createShape(s.shapeType)
            .setShapeType(s.shapeType)
            .setTexture(s.texture)
            .setStrokeColor(s.strokeColor)
            .setStrokeWidth(s.strokeWidth)
            .setTouchPointList(out)
    }

    @Test
    fun deltaCompression_40StepsOnDense300StrokePageStaysTinyAndRoundTripsBitExact() {
        val history = PageHistory<Shape>(60)
        val live = ArrayList<Shape>()
        // Base 260 existing strokes on dense page
        for (i in 0 until 260) {
            live += makeStroke(i)
        }
        // User writes 40 more strokes, recording each step in PageHistory
        for (i in 260 until 300) {
            history.recordBeforeState(live)
            live += makeStroke(i)
        }
        // User erases 2 strokes and then undoes 5 times (populating Redo stack too!)
        history.recordBeforeState(live)
        val erasedA = live.removeAt(10)
        val erasedB = live.removeAt(50)
        var current: List<Shape> = ArrayList(live)
        repeat(5) {
            current = history.undo(current)!!
        }

        val snap = history.exportSnapshot()
        assertEquals(36, snap.undoStates.size)
        assertEquals(5, snap.redoStates.size)

        val encoded = NotebookHistoryStore.encodeDeltaHistory(current, snap)
        // 300 strokes x 41 states naive would be > 1.5 MB; deduplicated RLE + GZIP must be < 6 KB!
        assertTrue(
            "Expected ultra-compact delta history < 6 KB, got ${encoded.size} bytes",
            encoded.size in 100..6_000,
        )

        // Simulate full app restart: reload currentShapes from SQLite INK3 blob
        val sqliteBlob = ShapeCodec.encodeShapes(current)
        val reloadedFromDb = ShapeCodec.decodeShapes(sqliteBlob)
        assertEquals(current.size, reloadedFromDb.size)

        val restoredSnap = NotebookHistoryStore.decodeDeltaHistory(encoded, reloadedFromDb)
        assertNotNull("Persisted delta history must decode cleanly against reloaded DB shapes", restoredSnap)

        val restoredHistory = PageHistory<Shape>(60)
        restoredHistory.restoreSnapshot(restoredSnap)
        assertTrue(restoredHistory.canUndo())
        assertTrue(restoredHistory.canRedo())
        assertEquals(36, restoredHistory.undoDepth())
        assertEquals(5, restoredHistory.redoDepth())

        // Step forward through all 5 Redo steps back to the post-erase state (298 strokes)
        var state = reloadedFromDb
        repeat(5) {
            state = restoredHistory.redo(state)!!
        }
        assertEquals(298, state.size)
        assertFalse(restoredHistory.canRedo())

        // Undo the erase step -> both erased strokes come back (300 strokes)!
        state = restoredHistory.undo(state)!!
        assertEquals(300, state.size)
        val hashesAfterUndoErase = state.map { ShapeCodec.computeShapeHash64(it) }.toSet()
        assertTrue(ShapeCodec.computeShapeHash64(erasedA) in hashesAfterUndoErase)
        assertTrue(ShapeCodec.computeShapeHash64(erasedB) in hashesAfterUndoErase)
    }

    @Test
    fun clearPageRecovery_survivesAppRestartViaDiskStore() {
        val tempRoot = Files.createTempDirectory("v056_hist_clear").toFile()
        try {
            val original = (0 until 50).map { makeStroke(it) }
            val history = PageHistory<Shape>()
            history.recordBeforeState(original)
            val cleared = emptyList<Shape>()

            NotebookHistoryStore.saveHistoryInRoot(tempRoot, "nb-math", "page-1", cleared, history.exportSnapshot())

            // Reopen app later -> page is empty in SQLite -> Undo restores all 50 strokes!
            val loaded = NotebookHistoryStore.loadHistoryFromRoot(tempRoot, "nb-math", "page-1", emptyList())
            assertNotNull(loaded)
            val restored = PageHistory<Shape>()
            restored.restoreSnapshot(loaded)
            val afterUndo = restored.undo(emptyList())
            assertNotNull(afterUndo)
            assertEquals(50, afterUndo!!.size)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun continuousScroll_orderAndFloatShiftRoundTripMatchesCleanly() {
        val p1Stroke = makeStroke(1, yOffset = 100f)
        val p2Stroke = makeStroke(2, yOffset = 2600f)
        val p1Stroke2 = makeStroke(3, yOffset = 400f)

        val history = PageHistory<Shape>()
        history.recordBeforeState(listOf(p1Stroke, p2Stroke))
        val virtualBeforeSave = listOf(p1Stroke, p2Stroke, p1Stroke2)

        val encoded = NotebookHistoryStore.encodeDeltaHistory(virtualBeforeSave, history.exportSnapshot())

        // Simulate partitioning into per-page SQLite blobs (p1 gets p1Stroke + p1Stroke2; p2 shifted by -2480)
        // and reloading back into virtual coordinates (order is now [p1Stroke, p1Stroke2, p2Stroke]!)
        val p1Reloaded = ShapeCodec.decodeShapes(ShapeCodec.encodeShapes(listOf(p1Stroke, p1Stroke2)))
        val p2Saved = ShapeCodec.decodeShapes(ShapeCodec.encodeShapes(listOf(shiftY(p2Stroke, -2480f))))
        val virtualReloaded = p1Reloaded + p2Saved.map { shiftY(it, +2480f) }

        val decoded = NotebookHistoryStore.decodeDeltaHistory(encoded, virtualReloaded)
        assertNotNull("Order-insensitive hash matching must survive Continuous Scroll partitioning", decoded)
        assertEquals(1, decoded!!.undoStates.size)
        assertEquals(2, decoded.undoStates[0].size)
    }

    @Test
    fun perNotebookIsolation_staleInvalidation_andLruStorageBudgetCap() {
        val tempRoot = Files.createTempDirectory("v056_hist_budget").toFile()
        try {
            // Notebook A and Notebook B keep completely independent histories
            val sA = listOf(makeStroke(10))
            val hA = PageHistory<Shape>().apply { recordBeforeState(emptyList()) }
            val sB = listOf(makeStroke(20), makeStroke(21))
            val hB = PageHistory<Shape>().apply { recordBeforeState(listOf(makeStroke(20))) }

            NotebookHistoryStore.saveHistoryInRoot(tempRoot, "nb-A", "p1", sA, hA.exportSnapshot())
            NotebookHistoryStore.saveHistoryInRoot(tempRoot, "nb-B", "p1", sB, hB.exportSnapshot())

            assertNotNull(NotebookHistoryStore.loadHistoryFromRoot(tempRoot, "nb-A", "p1", sA))
            assertNotNull(NotebookHistoryStore.loadHistoryFromRoot(tempRoot, "nb-B", "p1", sB))

            // External edit on nb-A (different strokes in DB) must safely return null & delete stale file
            val altered = listOf(makeStroke(999))
            assertNull(NotebookHistoryStore.loadHistoryFromRoot(tempRoot, "nb-A", "p1", altered))

            // Verify per-notebook LRU storage budget automatically evicts oldest history files
            val bigCleared = (0 until 40).map { makeStroke(100 + it, pointCount = 40) }
            val bigHist = PageHistory<Shape>().apply { recordBeforeState(bigCleared) }
            for (pageNum in 1..5) {
                NotebookHistoryStore.saveHistoryInRoot(
                    root = tempRoot,
                    notebookId = "nb-cap",
                    pageKey = "page-$pageNum",
                    currentShapes = emptyList(),
                    snapshot = bigHist.exportSnapshot(),
                    maxNotebookBytes = 12_000L, // Tight budget allowing only ~1-2 newest cleared pages
                )
                Thread.sleep(15L)
            }
            val remainingFiles = tempRoot.resolve("nb-cap").listFiles()?.filter { it.name.endsWith(".uhist") }.orEmpty()
            val totalBytes = remainingFiles.sumOf { it.length() }
            assertTrue("Oldest files should be evicted under tight cap, totalBytes=$totalBytes", totalBytes <= 12_000L || remainingFiles.size == 1)
            assertTrue("Most recent page history must be protected", remainingFiles.any { it.name == "page-5.uhist" })
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
