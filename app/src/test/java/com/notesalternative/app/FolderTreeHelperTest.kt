package com.notesalternative.app

import com.notesalternative.app.data.NotebookArchiveCodec
import com.notesalternative.app.data.StorageSettings
import com.notesalternative.app.model.FolderRecord
import com.notesalternative.app.model.FolderTreeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderTreeHelperTest {

    private val school = FolderRecord("f-school", "School", 1L, notebookCount = 0, parentId = null, subfolderCount = 1)
    private val year1 = FolderRecord("f-y1", "Year 1", 2L, notebookCount = 0, parentId = "f-school", subfolderCount = 1)
    private val semB = FolderRecord("f-sb", "Semester B", 3L, notebookCount = 1, parentId = "f-y1", subfolderCount = 2)
    private val calc2 = FolderRecord("f-calc", "Calculus 2", 4L, notebookCount = 3, parentId = "f-sb", subfolderCount = 0)
    private val signals = FolderRecord("f-sig", "Linear Systems", 5L, notebookCount = 2, parentId = "f-sb", subfolderCount = 1)
    private val hw = FolderRecord("f-hw", "Homework", 6L, notebookCount = 4, parentId = "f-sig", subfolderCount = 0)
    private val all = listOf(school, year1, semB, calc2, signals, hw)
    private val byId = all.associateBy { it.id }

    @Test
    fun buildsTopDownPathSegmentsAndClickableBreadcrumbChain() {
        assertEquals(
            listOf("School", "Year 1", "Semester B", "Linear Systems", "Homework"),
            FolderTreeHelper.buildPathSegments("f-hw", byId),
        )
        assertEquals(
            "School / Year 1 / Semester B / Calculus 2",
            FolderTreeHelper.buildPathString("f-calc", byId, " / "),
        )
        assertEquals(null, FolderTreeHelper.buildPathString(null, byId))
    }

    @Test
    fun collectsFullSubtreeAndPreventsCyclicFolderMoves() {
        val subtree = FolderTreeHelper.collectSubtreeFolderIds("f-sb", all)
        assertEquals(setOf("f-sb", "f-calc", "f-sig", "f-hw"), subtree)

        // Cannot move a folder into itself or any descendant
        assertFalse(FolderTreeHelper.canMoveFolder("f-school", "f-school", all))
        assertFalse(FolderTreeHelper.canMoveFolder("f-school", "f-hw", all))
        assertFalse(FolderTreeHelper.canMoveFolder("f-sb", "f-calc", all))

        // Valid moves to root or sibling/unrelated branches
        assertTrue(FolderTreeHelper.canMoveFolder("f-hw", null, all))
        assertTrue(FolderTreeHelper.canMoveFolder("f-hw", "f-calc", all))
        assertTrue(FolderTreeHelper.canMoveFolder("f-sig", "f-school", all))
    }

    @Test
    fun flattensNestedFoldersInIndentedPreorderExcludingSubtree() {
        val flat = FolderTreeHelper.flattenTreeForPicker(all)
        assertEquals(
            listOf(
                "School" to 0,
                "Year 1" to 1,
                "Semester B" to 2,
                "Calculus 2" to 3,
                "Linear Systems" to 3,
                "Homework" to 4,
            ),
            flat.map { it.folder.name to it.depth },
        )

        val excluded = FolderTreeHelper.collectSubtreeFolderIds("f-sig", all)
        val filtered = FolderTreeHelper.flattenTreeForPicker(all, excludedIds = excluded)
        assertEquals(listOf("School", "Year 1", "Semester B", "Calculus 2"), filtered.map { it.folder.name })
    }

    @Test
    fun cleansMultiLevelFolderPathsForStorageAndPdfExports() {
        assertEquals(
            "School/Year 1/Calculus 2",
            NotebookArchiveCodec.cleanFolderPath("School / Year 1 / Calculus 2"),
        )
        assertEquals(
            "Documents/Notes Alternative/School/Year 1/Calculus 2/",
            StorageSettings.buildDefaultPdfRelativePath("School/Year 1/Calculus 2"),
        )
        assertEquals(
            listOf("School", "Year 1", "Homework"),
            FolderTreeHelper.parseFolderPathSegments("School / Year 1 / Homework"),
        )
    }

    @Test
    fun formatsFolderContentsSummaryClearly() {
        assertEquals("1 folder", school.formatContentsSummary())
        assertEquals("2 folders  •  1 note", semB.formatContentsSummary())
        assertEquals("3 notes", calc2.formatContentsSummary())
    }
}
