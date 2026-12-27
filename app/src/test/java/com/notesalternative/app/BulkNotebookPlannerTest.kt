package com.notesalternative.app

import com.notesalternative.app.model.BulkNotebookPlanner
import com.notesalternative.app.model.FolderRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkNotebookPlannerTest {

    @Test
    fun tracksOrderedSelectionNumbersAcrossToggles() {
        val sel = LinkedHashSet<String>()
        assertTrue(BulkNotebookPlanner.toggleSelection(sel, "nb-a"))
        assertTrue(BulkNotebookPlanner.toggleSelection(sel, "nb-b"))
        assertTrue(BulkNotebookPlanner.toggleSelection(sel, "nb-c"))

        assertEquals(1, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-a"))
        assertEquals(2, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-b"))
        assertEquals(3, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-c"))
        assertEquals(0, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-missing"))

        // Deselecting #2 shifts #3 cleanly to #2
        assertFalse(BulkNotebookPlanner.toggleSelection(sel, "nb-b"))
        assertEquals(1, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-a"))
        assertEquals(0, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-b"))
        assertEquals(2, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-c"))
    }

    @Test
    fun togglesSelectAllAndDeselectAllForVisibleNotebooks() {
        val sel = LinkedHashSet<String>()
        val visible = listOf("n1", "n2", "n3")
        assertFalse(BulkNotebookPlanner.isAllVisibleSelected(sel, visible))

        assertTrue(BulkNotebookPlanner.toggleSelectAllVisible(sel, visible))
        assertTrue(BulkNotebookPlanner.isAllVisibleSelected(sel, visible))
        assertEquals(listOf("n1", "n2", "n3"), sel.toList())

        assertFalse(BulkNotebookPlanner.toggleSelectAllVisible(sel, visible))
        assertTrue(sel.isEmpty())
    }

    @Test
    fun reordersMergeItemsSafelyWithinBounds() {
        val ids = mutableListOf("lec1", "lec2", "lec3")
        assertFalse(BulkNotebookPlanner.moveOrderItem(ids, 0, -1))
        assertFalse(BulkNotebookPlanner.moveOrderItem(ids, 2, +1))

        assertTrue(BulkNotebookPlanner.moveOrderItem(ids, 2, -1))
        assertEquals(listOf("lec1", "lec3", "lec2"), ids)

        assertTrue(BulkNotebookPlanner.moveOrderItem(ids, 0, +1))
        assertEquals(listOf("lec3", "lec1", "lec2"), ids)
    }

    @Test
    fun suggestsCleanMergedTitlesUsingCommonPrefixOrFirstTitle() {
        assertEquals(
            "Signals Lecture (Merged)",
            BulkNotebookPlanner.suggestMergedTitle(listOf("Signals Lecture 1", "Signals Lecture 2", "Signals Lecture 3")),
        )
        assertEquals(
            "Circuits (Merged)",
            BulkNotebookPlanner.suggestMergedTitle(listOf("Circuits", "Magnetics")),
        )
        assertEquals(
            "Merged Notebook",
            BulkNotebookPlanner.suggestMergedTitle(emptyList()),
        )
    }

    @Test
    fun formatsBulkSelectionHeaderCrisply() {
        assertEquals("Tap notebooks to select", BulkNotebookPlanner.formatSelectionHeader(0, 0))
        assertEquals("1 notebook  •  1 page", BulkNotebookPlanner.formatSelectionHeader(1, 1))
        assertEquals("4 notebooks  •  182 pages", BulkNotebookPlanner.formatSelectionHeader(4, 182))
    }

    @Test
    fun formatsMixedFolderAndNotebookSelectionHeaders() {
        assertEquals(
            "Tap folders or notebooks to select",
            BulkNotebookPlanner.formatMixedSelectionHeader(0, 0, 0),
        )
        assertEquals("1 folder", BulkNotebookPlanner.formatMixedSelectionHeader(1, 0, 0))
        assertEquals("3 folders", BulkNotebookPlanner.formatMixedSelectionHeader(3, 0, 0))
        assertEquals("2 notebooks  •  15 pages", BulkNotebookPlanner.formatMixedSelectionHeader(0, 2, 15))
        assertEquals(
            "2 folders, 3 notebooks  •  42 pages",
            BulkNotebookPlanner.formatMixedSelectionHeader(2, 3, 42),
        )
    }

    @Test
    fun togglesSelectAllAcrossBothVisibleFoldersAndNotebooks() {
        val selFolders = LinkedHashSet<String>()
        val selNotebooks = LinkedHashSet<String>()
        val visFolders = listOf("f1", "f2")
        val visNotebooks = listOf("n1", "n2")

        assertFalse(BulkNotebookPlanner.isAllVisibleMixedSelected(selFolders, visFolders, selNotebooks, visNotebooks))
        assertTrue(BulkNotebookPlanner.toggleSelectAllVisibleMixed(selFolders, visFolders, selNotebooks, visNotebooks))
        assertTrue(BulkNotebookPlanner.isAllVisibleMixedSelected(selFolders, visFolders, selNotebooks, visNotebooks))
        assertEquals(listOf("f1", "f2"), selFolders.toList())
        assertEquals(listOf("n1", "n2"), selNotebooks.toList())

        // Unselecting one folder means not all visible items are selected
        BulkNotebookPlanner.toggleSelection(selFolders, "f2")
        assertFalse(BulkNotebookPlanner.isAllVisibleMixedSelected(selFolders, visFolders, selNotebooks, visNotebooks))

        // Select All re-selects the missing folder cleanly
        assertTrue(BulkNotebookPlanner.toggleSelectAllVisibleMixed(selFolders, visFolders, selNotebooks, visNotebooks))
        assertTrue(BulkNotebookPlanner.isAllVisibleMixedSelected(selFolders, visFolders, selNotebooks, visNotebooks))

        // Deselect All clears both sets
        assertFalse(BulkNotebookPlanner.toggleSelectAllVisibleMixed(selFolders, visFolders, selNotebooks, visNotebooks))
        assertTrue(selFolders.isEmpty())
        assertTrue(selNotebooks.isEmpty())
    }

    @Test
    fun excludesSelectedFoldersAndAllTheirDescendantsAsBulkMoveTargets() {
        val folders = listOf(
            FolderRecord("school", "School", 1L, 0, 0L, null, 2),
            FolderRecord("yr1", "Year 1", 2L, 0, 0L, "school", 1),
            FolderRecord("calc", "Calculus", 3L, 2, 0L, "yr1", 0),
            FolderRecord("yr2", "Year 2", 4L, 1, 0L, "school", 0),
            FolderRecord("personal", "Personal", 5L, 3, 0L, null, 0),
        )
        val excluded = BulkNotebookPlanner.collectExcludedMoveTargets(setOf("yr1"), folders)
        assertEquals(setOf("yr1", "calc"), excluded)
        assertTrue("school" !in excluded)
        assertTrue("yr2" !in excluded)
        assertTrue("personal" !in excluded)

        val multiExcluded = BulkNotebookPlanner.collectExcludedMoveTargets(setOf("school", "personal"), folders)
        assertEquals(setOf("school", "yr1", "calc", "yr2", "personal"), multiExcluded)
    }
}
