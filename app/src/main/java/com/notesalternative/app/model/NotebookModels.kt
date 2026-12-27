package com.notesalternative.app.model

enum class NotebookScrollMode(val id: String, val label: String) {
    PAGED("paged", "Paged A4"),
    CONTINUOUS("continuous", "Infinite Scroll A4"),
    ;

    companion object {
        fun fromId(raw: String?): NotebookScrollMode {
            return values().firstOrNull { it.id == raw } ?: PAGED
        }
    }
}

data class FolderRecord(
    val id: String,
    val name: String,
    val createdAt: Long,
    val notebookCount: Int = 0,
    val deletedAt: Long = 0L,
    val parentId: String? = null,
    val subfolderCount: Int = 0,
) {
    fun formatContentsSummary(): String {
        return when {
            subfolderCount > 0 && notebookCount > 0 -> {
                val fWord = if (subfolderCount == 1) "1 folder" else "$subfolderCount folders"
                val nWord = if (notebookCount == 1) "1 note" else "$notebookCount notes"
                "$fWord  •  $nWord"
            }
            subfolderCount > 0 -> if (subfolderCount == 1) "1 folder" else "$subfolderCount folders"
            notebookCount == 1 -> "1 note"
            else -> "$notebookCount notes"
        }
    }
}

data class NotebookRecord(
    val id: String,
    val folderId: String?,
    val title: String,
    val defaultTemplate: PageTemplate,
    val createdAt: Long,
    val updatedAt: Long,
    val pageCount: Int = 1,
    val pdfPath: String? = null,
    val scrollMode: NotebookScrollMode = NotebookScrollMode.PAGED,
    val deletedAt: Long = 0L,
    val defaultCustomTemplateId: String? = null,
) {
    val isPdfNotebook: Boolean
        get() = !pdfPath.isNullOrBlank()

    val isContinuousScroll: Boolean
        get() = scrollMode == NotebookScrollMode.CONTINUOUS

    val defaultTemplateRef: String
        get() = if (!defaultCustomTemplateId.isNullOrBlank()) "custom:$defaultCustomTemplateId" else defaultTemplate.id
}

data class PageRecord(
    val id: String,
    val notebookId: String,
    val pageIndex: Int,
    val template: PageTemplate,
    val widthPx: Int,
    val heightPx: Int,
    val updatedAt: Long,
    val pdfPageIndex: Int = -1,
    val title: String = "",
    val isBookmarked: Boolean = false,
    val customTemplateId: String? = null,
) {
    val isPdfPage: Boolean
        get() = pdfPageIndex >= 0

    val hasTitle: Boolean
        get() = title.isNotBlank()

    val templateRef: String
        get() = if (!customTemplateId.isNullOrBlank()) "custom:$customTemplateId" else template.id
}

data class PageHeadingRecord(
    val id: String,
    val notebookId: String,
    val pageId: String,
    val title: String,
    val anchorY: Float,
    val previewPath: String?,
    val createdAt: Long,
)

data class PageImage(
    val id: String,
    val pageId: String,
    val filePath: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val zOrder: Int = 0,
    val locked: Boolean = false,
)

data class StudyTape(
    val id: String,
    val pageId: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val revealed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun containsPagePoint(px: Float, py: Float, hitPad: Float = 14f): Boolean {
        return px >= (x - hitPad) &&
            px <= (x + width + hitPad) &&
            py >= (y - hitPad) &&
            py <= (y + height + hitPad)
    }
}
