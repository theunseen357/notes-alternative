package com.notesalternative.app.model

import com.notesalternative.app.data.NotebookArchiveCodec

/**
 * Pure JVM-testable helper for arbitrary-depth nested folder trees:
 * path resolution, clickable breadcrumb chains, subtree traversal, cycle prevention,
 * and indented hierarchical flattening for Move / Save folder pickers.
 */
object FolderTreeHelper {

    data class IndentedFolder(
        val folder: FolderRecord,
        val depth: Int,
        val fullPath: String,
    )

    /**
     * Walks [folderId] up through [FolderRecord.parentId] to the root (with cycle guard),
     * returning ancestor folders in top-down order (root first, [folderId] last).
     */
    fun buildFolderChain(
        folderId: String?,
        foldersById: Map<String, FolderRecord>,
    ): List<FolderRecord> {
        if (folderId.isNullOrBlank()) return emptyList()
        val chain = ArrayList<FolderRecord>()
        val visited = HashSet<String>()
        var curId: String? = folderId
        while (!curId.isNullOrBlank() && visited.add(curId)) {
            val f = foldersById[curId] ?: break
            chain += f
            curId = f.parentId
        }
        chain.reverse()
        return chain
    }

    fun buildPathSegments(
        folderId: String?,
        foldersById: Map<String, FolderRecord>,
    ): List<String> {
        return buildFolderChain(folderId, foldersById).map { it.name }
    }

    fun buildPathString(
        folderId: String?,
        foldersById: Map<String, FolderRecord>,
        separator: String = " / ",
    ): String? {
        val segs = buildPathSegments(folderId, foldersById)
        return if (segs.isEmpty()) null else segs.joinToString(separator)
    }

    /**
     * Collects [rootFolderId] and all descendant folder IDs recursively (with cycle guard).
     */
    fun collectSubtreeFolderIds(
        rootFolderId: String,
        allFolders: List<FolderRecord>,
    ): Set<String> {
        val childrenByParent = HashMap<String, MutableList<String>>()
        for (f in allFolders) {
            val p = f.parentId ?: continue
            childrenByParent.getOrPut(p) { mutableListOf() }.add(f.id)
        }
        val out = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        out.add(rootFolderId)
        queue.addLast(rootFolderId)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (child in childrenByParent[cur].orEmpty()) {
                if (out.add(child)) {
                    queue.addLast(child)
                }
            }
        }
        return out
    }

    /**
     * Returns `true` if moving [folderId] under [targetParentId] (null = Library root)
     * keeps the folder tree strictly acyclic.
     */
    fun canMoveFolder(
        folderId: String,
        targetParentId: String?,
        allFolders: List<FolderRecord>,
    ): Boolean {
        if (targetParentId == null) return true
        if (targetParentId == folderId) return false
        val subtree = collectSubtreeFolderIds(folderId, allFolders)
        return targetParentId !in subtree
    }

    /**
     * Flattens [allFolders] in depth-first preorder so folder pickers display an intuitive
     * indented hierarchy (`School`, `  ↳ Year 1`, `    ↳ Calculus 2`), optionally excluding
     * [excludedIds] (e.g. a folder and its own descendants during Move Folder).
     */
    fun flattenTreeForPicker(
        allFolders: List<FolderRecord>,
        excludedIds: Set<String> = emptySet(),
    ): List<IndentedFolder> {
        val active = allFolders.filter { it.id !in excludedIds }
        val activeById = active.associateBy { it.id }
        val childrenByParent = HashMap<String?, MutableList<FolderRecord>>()
        for (f in active) {
            val effectiveParent = f.parentId?.takeIf { it in activeById }
            childrenByParent.getOrPut(effectiveParent) { mutableListOf() }.add(f)
        }
        for (list in childrenByParent.values) {
            list.sortBy { it.name.lowercase() }
        }
        val out = ArrayList<IndentedFolder>(active.size)
        val visited = HashSet<String>()

        fun dfs(parentId: String?, depth: Int, prefix: String) {
            for (f in childrenByParent[parentId].orEmpty()) {
                if (!visited.add(f.id)) continue
                val path = if (prefix.isEmpty()) f.name else "$prefix / ${f.name}"
                out += IndentedFolder(f, depth, path)
                dfs(f.id, depth + 1, path)
            }
        }
        dfs(null, 0, "")
        return out
    }

    /**
     * Splits a slash-separated folder path (e.g. `"School/Year 1/Calculus 2"`) into clean
     * filesystem-safe segments, skipping blank segments and preserving Unicode/Hebrew names.
     */
    fun parseFolderPathSegments(rawPath: String?): List<String> {
        if (rawPath.isNullOrBlank()) return emptyList()
        return rawPath.split('/', '\\')
            .mapNotNull { seg ->
                val trimmed = seg.trim()
                if (trimmed.isEmpty()) null else NotebookArchiveCodec.cleanFolderName(trimmed)
            }
    }

    fun formatIndentedLabel(entry: IndentedFolder): String {
        if (entry.depth <= 0) return entry.folder.name
        val indent = "    ".repeat((entry.depth - 1).coerceAtMost(5))
        return "$indent↳ ${entry.folder.name}"
    }
}
