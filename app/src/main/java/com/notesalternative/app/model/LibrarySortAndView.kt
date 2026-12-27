package com.notesalternative.app.model

import java.util.Locale

enum class LibrarySortOrder(val id: String, val label: String, val shortLabel: String) {
    MODIFIED_DESC("modified_desc", "Last Modified (Newest)", "Recent"),
    MODIFIED_ASC("modified_asc", "Last Modified (Oldest)", "Oldest"),
    NAME_ASC("name_asc", "Name (A → Z)", "A–Z"),
    NAME_DESC("name_desc", "Name (Z → A)", "Z–A"),
    CREATED_DESC("created_desc", "Date Created (Newest)", "Created"),
    ;

    companion object {
        fun fromId(raw: String?): LibrarySortOrder {
            return values().firstOrNull { it.id == raw } ?: MODIFIED_DESC
        }
    }
}

enum class LibraryViewMode(val id: String, val label: String, val shortLabel: String) {
    LARGE_GRID("large_grid", "Large Grid", "Large"),
    COMPACT_GRID("compact_grid", "Compact Grid", "Compact"),
    LIST("list", "Rows (List)", "Rows"),
    ;

    fun next(): LibraryViewMode {
        val all = values()
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromId(raw: String?): LibraryViewMode {
            return values().firstOrNull { it.id == raw } ?: LARGE_GRID
        }
    }
}

object LibrarySorter {

    @JvmStatic
    fun sortNotebooks(items: List<NotebookRecord>, order: LibrarySortOrder): List<NotebookRecord> {
        return when (order) {
            LibrarySortOrder.MODIFIED_DESC -> items.sortedByDescending { it.updatedAt }
            LibrarySortOrder.MODIFIED_ASC -> items.sortedBy { it.updatedAt }
            LibrarySortOrder.NAME_ASC -> items.sortedBy { it.title.lowercase(Locale.US) }
            LibrarySortOrder.NAME_DESC -> items.sortedByDescending { it.title.lowercase(Locale.US) }
            LibrarySortOrder.CREATED_DESC -> items.sortedByDescending { it.createdAt }
        }
    }

    @JvmStatic
    fun sortFolders(items: List<FolderRecord>, order: LibrarySortOrder): List<FolderRecord> {
        return when (order) {
            LibrarySortOrder.NAME_ASC -> items.sortedBy { it.name.lowercase(Locale.US) }
            LibrarySortOrder.NAME_DESC -> items.sortedByDescending { it.name.lowercase(Locale.US) }
            LibrarySortOrder.MODIFIED_ASC -> items.sortedBy { it.createdAt }
            LibrarySortOrder.MODIFIED_DESC,
            LibrarySortOrder.CREATED_DESC -> items.sortedByDescending { it.createdAt }
        }
    }

    @JvmStatic
    fun computeSpanCount(widthDp: Float, viewMode: LibraryViewMode): Int {
        return when (viewMode) {
            LibraryViewMode.LIST -> 1
            LibraryViewMode.LARGE_GRID -> (widthDp / 195f).toInt().coerceIn(3, 4)
            LibraryViewMode.COMPACT_GRID -> (widthDp / 138f).toInt().coerceIn(4, 6)
        }
    }
}
