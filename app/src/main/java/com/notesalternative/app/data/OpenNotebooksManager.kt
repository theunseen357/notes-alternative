package com.notesalternative.app.data

import com.notesalternative.app.model.NotebookRecord

/**
 * Tracks multiple notebooks open in parallel inside NoteEditorActivity so the user
 * can switch between open notebooks (e.g., PDF textbook + notes) in 1 tap while preserving
 * each notebook's active page index.
 */
object OpenNotebooksManager {

    private const val MAX_OPEN_TABS = 12

    data class OpenNotebookTab(
        val notebookId: String,
        val title: String,
        val isPdf: Boolean,
        val currentPageIndex: Int,
        val pageCount: Int,
    )

    private val openTabs = LinkedHashMap<String, OpenNotebookTab>()

    @Synchronized
    fun openOrUpdate(notebook: NotebookRecord, currentPageIndex: Int, pageCount: Int) {
        val safeCount = pageCount.coerceAtLeast(1)
        val safeIdx = currentPageIndex.coerceIn(0, safeCount - 1)
        val existing = openTabs[notebook.id]
        if (existing == null && openTabs.size >= MAX_OPEN_TABS) {
            val oldestKey = openTabs.keys.firstOrNull()
            if (oldestKey != null) openTabs.remove(oldestKey)
        }
        openTabs[notebook.id] = OpenNotebookTab(
            notebookId = notebook.id,
            title = notebook.title,
            isPdf = notebook.isPdfNotebook,
            currentPageIndex = safeIdx,
            pageCount = safeCount,
        )
    }

    @Synchronized
    fun getSavedPageIndex(notebookId: String): Int {
        return openTabs[notebookId]?.currentPageIndex ?: 0
    }

    @Synchronized
    fun listOpenTabs(): List<OpenNotebookTab> {
        return openTabs.values.toList()
    }

    @Synchronized
    fun openCount(): Int = openTabs.size

    @Synchronized
    fun closeTab(notebookId: String): String? {
        openTabs.remove(notebookId)
        return openTabs.keys.lastOrNull()
    }

    @Synchronized
    fun pruneMissing(validNotebookIds: Set<String>) {
        val it = openTabs.keys.iterator()
        while (it.hasNext()) {
            if (it.next() !in validNotebookIds) {
                it.remove()
            }
        }
    }
}
