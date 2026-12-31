package com.notesalternative.app

import com.notesalternative.app.model.AutoShapeRecognizer
import com.notesalternative.app.model.PageJumpHistory
import com.notesalternative.app.model.QuickTableGenerator
import com.notesalternative.app.model.SplitScreenGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class QuickTableAndJumpHistoryTest {

    // ---- QuickTableGenerator ----

    @Test
    fun quickTable_strokeCountsAndHeaderDoubleRule() {
        val withHeader = QuickTableGenerator.generateTable(
            rawSpec = QuickTableGenerator.TableSpec(rows = 3, cols = 4, headerRow = true, snapToGrid = false),
            visibleLeft = 0f,
            visibleTop = 0f,
            visibleWidth = 1754f,
            visibleHeight = 2480f,
            gridSnap = null,
        )
        // (3 + 1) horizontal + 1 header double-rule + (4 + 1) vertical = 10 strokes
        assertEquals(10, withHeader.strokeCount)
        assertEquals(QuickTableGenerator.expectedStrokeCount(3, 4, true), withHeader.strokeCount)
        assertTrue(withHeader.hasHeaderDoubleRule)
        assertEquals(4, withHeader.rowYs.size)
        assertEquals(5, withHeader.colXs.size)

        val noHeader = QuickTableGenerator.generateTable(
            rawSpec = QuickTableGenerator.TableSpec(rows = 4, cols = 4, headerRow = false, snapToGrid = false),
            visibleLeft = 0f,
            visibleTop = 0f,
            visibleWidth = 1754f,
            visibleHeight = 2480f,
            gridSnap = null,
        )
        // (4 + 1) + (4 + 1) = 10 strokes, no extra header rule
        assertEquals(10, noHeader.strokeCount)
        assertFalse(noHeader.hasHeaderDoubleRule)

        // Single-row table omits header double-rule even if headerRow=true
        val singleRow = QuickTableGenerator.generateTable(
            rawSpec = QuickTableGenerator.TableSpec(rows = 1, cols = 3, headerRow = true, snapToGrid = false),
            visibleLeft = 0f,
            visibleTop = 0f,
            visibleWidth = 1754f,
            visibleHeight = 2480f,
            gridSnap = null,
        )
        assertEquals(6, singleRow.strokeCount) // 2 horizontal + 4 vertical
        assertFalse(singleRow.hasHeaderDoubleRule)
    }

    @Test
    fun quickTable_snapsAllGridLinesToPaperGrid() {
        val grid = AutoShapeRecognizer.GridSnapSpec(
            originX = 60f,
            originY = 80f,
            stepX = 50f,
            stepY = 50f,
            minX = 60f,
            maxX = 1660f,
            minY = 80f,
            maxY = 2380f,
        )
        val geom = QuickTableGenerator.generateTable(
            rawSpec = QuickTableGenerator.TableSpec(rows = 4, cols = 3, headerRow = true, snapToGrid = true),
            visibleLeft = 0f,
            visibleTop = 0f,
            visibleWidth = 1754f,
            visibleHeight = 2480f,
            gridSnap = grid,
        )
        for (x in geom.colXs) {
            val rem = abs((x - grid.originX) % grid.stepX)
            assertTrue("colX=$x must align to grid step=${grid.stepX} (rem=$rem)", rem < 0.01f || abs(rem - grid.stepX) < 0.01f)
        }
        for (y in geom.rowYs) {
            val rem = abs((y - grid.originY) % grid.stepY)
            assertTrue("rowY=$y must align to grid step=${grid.stepY} (rem=$rem)", rem < 0.01f || abs(rem - grid.stepY) < 0.01f)
        }
        assertTrue(geom.left >= grid.minX - 0.01f && geom.right <= grid.maxX + 0.01f)
        assertTrue(geom.top >= grid.minY - 0.01f && geom.bottom <= grid.maxY + 0.01f)
    }

    @Test
    fun quickTable_clampsOutOfRangeDimensionsAndCentersInViewport() {
        val clamped = QuickTableGenerator.TableSpec(rows = 99, cols = 0, headerRow = true).normalized()
        assertEquals(QuickTableGenerator.MAX_ROWS, clamped.rows)
        assertEquals(QuickTableGenerator.MIN_COLS, clamped.cols)

        val zoomed = QuickTableGenerator.generateTable(
            rawSpec = QuickTableGenerator.TableSpec(rows = 2, cols = 2, headerRow = false, snapToGrid = false),
            visibleLeft = 400f,
            visibleTop = 3000f,
            visibleWidth = 900f,
            visibleHeight = 1100f,
            gridSnap = null,
        )
        val cx = (zoomed.left + zoomed.right) * 0.5f
        val cy = (zoomed.top + zoomed.bottom) * 0.5f
        assertEquals(850f, cx, 1f)
        assertEquals(3550f, cy, 1f)
        assertTrue(QuickTableGenerator.PRESETS.isNotEmpty())
    }

    // ---- PageJumpHistory ----

    @Test
    fun pageJumpHistory_recordsOnlyNonSequentialOrExplicitJumpsAndBouncesBack() {
        val history = PageJumpHistory()
        assertNull(history.formatPillLabel(0))

        // Sequential +1 swipe should NOT spawn a jump-back pill
        assertFalse(history.recordJump(PageJumpHistory.JumpAnchor(pageIndex = 0), toPageIndex = 1))
        assertNull(history.activeReturnAnchor)

        // Jump from page 12 (idx 11, continuous offset -27400f) to page 1 (idx 0)
        assertTrue(
            history.recordJump(
                from = PageJumpHistory.JumpAnchor(pageIndex = 11, scrollOffsetY = -27400f, isContinuous = true),
                toPageIndex = 0,
            ),
        )
        assertEquals("\u21A9 p.12", history.formatPillLabel(currentPageIndex = 0))
        // Hidden if already standing on origin page
        assertNull(history.formatPillLabel(currentPageIndex = 11))

        // 1-tap Jump Back returns exact anchor and swaps return anchor to p.1 for instant toggle bounce
        val returned = history.consumeJumpBack(
            current = PageJumpHistory.JumpAnchor(pageIndex = 0, scrollOffsetY = -120f, isContinuous = true),
            allowToggleBounce = true,
        )
        assertNotNull(returned)
        assertEquals(11, returned!!.pageIndex)
        assertEquals(-27400f, returned.scrollOffsetY, 0.01f)
        assertEquals("\u21A9 p.1", history.formatPillLabel(currentPageIndex = 11))

        // Explicit 1-page jump via Search / Go-to-Page still records origin
        history.clear()
        assertTrue(
            history.recordJump(
                from = PageJumpHistory.JumpAnchor(pageIndex = 3),
                toPageIndex = 4,
                explicitNonSequentialJump = true,
            ),
        )
        assertEquals("\u21A9 p.4", history.formatPillLabel(currentPageIndex = 4))

        // Walking sequentially back onto page 4 clears the pill automatically
        assertFalse(history.recordJump(PageJumpHistory.JumpAnchor(pageIndex = 4), toPageIndex = 3))
        assertNull(history.activeReturnAnchor)
    }

    @Test
    fun pageJumpHistory_tracksPageInsertionsAndDismissal() {
        val history = PageJumpHistory()
        history.recordJump(PageJumpHistory.JumpAnchor(pageIndex = 5), toPageIndex = 0, explicitNonSequentialJump = true)
        assertEquals("\u21A9 p.6", history.formatPillLabel(0))

        // Inserting a page at index 2 shifts saved origin 5 -> 6 (Page 7)
        history.onPageInsertedAt(insertedIndex = 2, newPageCount = 10)
        assertEquals("\u21A9 p.7", history.formatPillLabel(0))

        // Inserting a page after index 6 leaves it unchanged
        history.onPageInsertedAt(insertedIndex = 8, newPageCount = 11)
        assertEquals("\u21A9 p.7", history.formatPillLabel(0))

        history.dismiss()
        assertNull(history.activeReturnAnchor)
    }

    // ---- Same-Notebook Split Screen Helpers ----

    @Test
    fun splitScreenGeometry_sameNotebookPageSelectionAndIndexSync() {
        assertEquals(0, SplitScreenGeometry.pickComplementaryPageIndex(0, 1))
        assertEquals(1, SplitScreenGeometry.pickComplementaryPageIndex(0, 2))
        assertEquals(0, SplitScreenGeometry.pickComplementaryPageIndex(1, 2))
        assertEquals(0, SplitScreenGeometry.pickComplementaryPageIndex(7, 12))

        // Insert before/at top split page shifts top index right
        assertEquals(4, SplitScreenGeometry.adjustSplitIndexAfterInsert(splitPageIdx = 3, insertedAtIdx = 1, newPageCount = 10))
        assertEquals(4, SplitScreenGeometry.adjustSplitIndexAfterInsert(splitPageIdx = 3, insertedAtIdx = 3, newPageCount = 10))
        assertEquals(3, SplitScreenGeometry.adjustSplitIndexAfterInsert(splitPageIdx = 3, insertedAtIdx = 5, newPageCount = 10))

        // Delete before top split page shifts top index left
        assertEquals(2, SplitScreenGeometry.adjustSplitIndexAfterDelete(splitPageIdx = 3, deletedIdx = 1, newPageCount = 8))
        assertEquals(3, SplitScreenGeometry.adjustSplitIndexAfterDelete(splitPageIdx = 3, deletedIdx = 5, newPageCount = 8))

        // Pane title formatting
        assertEquals("Signals", SplitScreenGeometry.formatPaneTitle("Signals", sameNotebookSplit = false, isTopPane = true))
        assertEquals("Signals  \u2022  Top", SplitScreenGeometry.formatPaneTitle("Signals", sameNotebookSplit = true, isTopPane = true))
        assertEquals("Signals  \u2022  Bottom", SplitScreenGeometry.formatPaneTitle("Signals", sameNotebookSplit = true, isTopPane = false))
    }
}
