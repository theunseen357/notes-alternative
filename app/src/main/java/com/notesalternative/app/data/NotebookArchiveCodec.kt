package com.notesalternative.app.data

import com.notesalternative.app.model.PageImage
import com.notesalternative.app.model.PageTemplate
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Portable, self-contained `.notesalt` ZIP archive codec for saving & restoring complete notebooks
 * (metadata, folder name, all pages + Onyx shape blobs, embedded images/snips, and attached PDF)
 * inside any user-chosen Notebook Save Folder. Also reads & migrates legacy `.inkcraft` archives.
 *
 * Pure JVM/Java ZIP + UTF-8 text metadata (zero Android framework dependencies).
 */
object NotebookArchiveCodec {

    const val FILE_EXTENSION = ".notesalt"
    const val LEGACY_FILE_EXTENSION = ".inkcraft"
    val SUPPORTED_EXTENSIONS: List<String> = listOf(FILE_EXTENSION, LEGACY_FILE_EXTENSION)
    const val MIME_TYPE = "application/octet-stream"

    data class PageBundle(
        val id: String,
        val pageIndex: Int,
        val template: PageTemplate,
        val pdfPageIndex: Int,
        val widthPx: Int,
        val heightPx: Int,
        val updatedAt: Long,
        val shapesBlob: ByteArray,
        val title: String = "",
        val isBookmarked: Boolean = false,
        val customTemplateId: String? = null,
    )

    data class CustomTemplateBundle(
        val id: String,
        val name: String,
        val fileName: String,
        val isPdf: Boolean,
        val fileBytes: ByteArray,
    )

    data class ImageBundle(
        val id: String,
        val pageId: String,
        val entryName: String,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val zOrder: Int,
        val fileBytes: ByteArray,
        val locked: Boolean = false,
    )

    data class NotebookBundle(
        val id: String,
        val title: String,
        val folderName: String?,
        val defaultTemplate: PageTemplate,
        val createdAt: Long,
        val updatedAt: Long,
        val pages: List<PageBundle>,
        val images: List<ImageBundle>,
        val pdfBytes: ByteArray?,
        val defaultCustomTemplateId: String? = null,
        val customTemplates: List<CustomTemplateBundle> = emptyList(),
    )

    /**
     * Produces a clean, human-readable filename or folder segment preserving Unicode/Hebrew letters
     * and spaces while stripping only characters illegal on Android/Windows/macOS filesystems.
     */
    fun sanitizeFileSegment(raw: String, fallback: String): String {
        val cleaned = raw
            .replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .trim()
            .take(120)
            .trim()
            .trim('.')
            .trim()
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") fallback else cleaned
    }

    fun cleanArchiveBaseName(title: String): String = sanitizeFileSegment(title, "Notebook")

    fun cleanFolderName(folderName: String?): String? {
        if (folderName.isNullOrBlank()) return null
        return sanitizeFileSegment(folderName, "Folder")
    }

    /**
     * Sanitizes a slash-separated nested folder path (e.g. `"School/Year 1/Calculus 2"`),
     * cleaning every individual segment and joining them with `/`.
     */
    fun cleanFolderPath(rawPath: String?): String? {
        if (rawPath.isNullOrBlank()) return null
        val cleaned = rawPath.split('/', '\\')
            .mapNotNull { seg ->
                val trimmed = seg.trim()
                if (trimmed.isEmpty()) null else cleanFolderName(trimmed)
            }
        return if (cleaned.isEmpty()) null else cleaned.joinToString("/")
    }

    /**
     * Clean filename without random ID suffixes (e.g. `test.notesalt` or `Signals 1.notesalt`).
     * Only appends ` (2)`, ` (3)`, etc. when another notebook in the same folder has the exact same name.
     */
    fun archiveFileName(title: String, duplicateIndex: Int = 1): String {
        val base = cleanArchiveBaseName(title)
        return if (duplicateIndex <= 1) {
            "$base$FILE_EXTENSION"
        } else {
            "$base ($duplicateIndex)$FILE_EXTENSION"
        }
    }

    /**
     * Legacy random-ID suffixes (`__<shortId>.notesalt`, `__<shortId>.inkcraft`) used in v0.1..v0.15,
     * kept strictly so syncing/deleting automatically cleans up older suffixed backups.
     */
    fun legacyIdSuffixes(notebookId: String): List<String> {
        val shortId = notebookId.replace("-", "").take(8).ifEmpty { "00000000" }
        return SUPPORTED_EXTENSIONS.map { ext -> "__${shortId}$ext" }
    }

    fun isArchiveFileName(name: String): Boolean {
        return SUPPORTED_EXTENSIONS.any { ext -> name.endsWith(ext, ignoreCase = true) }
    }

    fun writeArchive(bundle: NotebookBundle, outputStream: OutputStream) {
        ZipOutputStream(BufferedOutputStream(outputStream)).use { zos ->
            // 1. meta.txt
            val meta = StringBuilder().apply {
                append("version=1\n")
                append("id=").append(escapeValue(bundle.id)).append('\n')
                append("title=").append(escapeValue(bundle.title)).append('\n')
                append("folderName=").append(escapeValue(bundle.folderName.orEmpty())).append('\n')
                append("defaultTemplate=").append(CustomTemplateStore.toTemplateRef(bundle.defaultTemplate, bundle.defaultCustomTemplateId)).append('\n')
                append("createdAt=").append(bundle.createdAt).append('\n')
                append("updatedAt=").append(bundle.updatedAt).append('\n')
                append("hasPdf=").append(bundle.pdfBytes != null).append('\n')
            }.toString()
            putEntry(zos, "meta.txt", meta.toByteArray(Charsets.UTF_8))

            // 2. pages.txt + shapes/<pageId>.bin
            val pagesTxt = StringBuilder()
            for (p in bundle.pages) {
                pagesTxt.append("page|")
                    .append(escapePipe(p.id)).append('|')
                    .append(p.pageIndex).append('|')
                    .append(CustomTemplateStore.toTemplateRef(p.template, p.customTemplateId)).append('|')
                    .append(p.pdfPageIndex).append('|')
                    .append(p.widthPx).append('|')
                    .append(p.heightPx).append('|')
                    .append(p.updatedAt).append('|')
                    .append(escapePipe(p.title)).append('|')
                    .append(if (p.isBookmarked) "1" else "0").append('\n')
                putEntry(zos, "shapes/${p.id}.bin", p.shapesBlob)
            }
            putEntry(zos, "pages.txt", pagesTxt.toString().toByteArray(Charsets.UTF_8))

            // 3. images.txt + media/<entryName>
            val imagesTxt = StringBuilder()
            for (img in bundle.images) {
                imagesTxt.append("img|")
                    .append(escapePipe(img.id)).append('|')
                    .append(escapePipe(img.pageId)).append('|')
                    .append(escapePipe(img.entryName)).append('|')
                    .append(img.x).append('|')
                    .append(img.y).append('|')
                    .append(img.width).append('|')
                    .append(img.height).append('|')
                    .append(img.zOrder).append('|')
                    .append(if (img.locked) "1" else "0").append('\n')
                putEntry(zos, "media/${img.entryName}", img.fileBytes)
            }
            putEntry(zos, "images.txt", imagesTxt.toString().toByteArray(Charsets.UTF_8))

            // 4. Optional PDF background
            if (bundle.pdfBytes != null) {
                putEntry(zos, "document.pdf", bundle.pdfBytes)
            }

            // 5. Optional embedded Custom User Templates
            if (bundle.customTemplates.isNotEmpty()) {
                val tplTxt = StringBuilder()
                for (ct in bundle.customTemplates) {
                    tplTxt.append("tpl|")
                        .append(escapePipe(ct.id)).append('|')
                        .append(escapePipe(ct.name)).append('|')
                        .append(escapePipe(ct.fileName)).append('|')
                        .append(if (ct.isPdf) "1" else "0").append('\n')
                    putEntry(zos, "templates/${ct.fileName}", ct.fileBytes)
                }
                putEntry(zos, "templates.txt", tplTxt.toString().toByteArray(Charsets.UTF_8))
            }
        }
    }

    fun readArchive(inputStream: InputStream): NotebookBundle? {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val baos = ByteArrayOutputStream()
                    zis.copyTo(baos)
                    entries[entry.name] = baos.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val metaBytes = entries["meta.txt"] ?: return null
        val metaMap = HashMap<String, String>()
        for (line in metaBytes.toString(Charsets.UTF_8).lineSequence()) {
            val eq = line.indexOf('=')
            if (eq > 0) {
                metaMap[line.substring(0, eq).trim()] = unescapeValue(line.substring(eq + 1))
            }
        }

        val id = metaMap["id"]?.takeIf { it.isNotBlank() } ?: return null
        val title = metaMap["title"]?.takeIf { it.isNotBlank() } ?: "Restored Notebook"
        val folderName = metaMap["folderName"]?.takeIf { it.isNotBlank() }
        val rawDefaultTemplate = metaMap["defaultTemplate"] ?: PageTemplate.BLANK.id
        val defaultTemplate = PageTemplate.fromId(rawDefaultTemplate)
        val defaultCustomTemplateId = CustomTemplateStore.parseCustomTemplateId(rawDefaultTemplate)
        val createdAt = metaMap["createdAt"]?.toLongOrNull() ?: System.currentTimeMillis()
        val updatedAt = metaMap["updatedAt"]?.toLongOrNull() ?: createdAt

        val pages = mutableListOf<PageBundle>()
        entries["pages.txt"]?.toString(Charsets.UTF_8)?.lineSequence()?.forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("page|")) {
                val parts = trimmed.split("|")
                if (parts.size >= 8) {
                    val pageId = parts[1]
                    val rawTpl = parts[3]
                    pages += PageBundle(
                        id = pageId,
                        pageIndex = parts[2].toIntOrNull() ?: pages.size,
                        template = PageTemplate.fromId(rawTpl),
                        pdfPageIndex = parts[4].toIntOrNull() ?: -1,
                        widthPx = parts[5].toIntOrNull() ?: 0,
                        heightPx = parts[6].toIntOrNull() ?: 0,
                        updatedAt = parts[7].toLongOrNull() ?: updatedAt,
                        shapesBlob = entries["shapes/$pageId.bin"] ?: ByteArray(0),
                        title = if (parts.size >= 9) parts[8] else "",
                        isBookmarked = if (parts.size >= 10) parts[9] == "1" else false,
                        customTemplateId = CustomTemplateStore.parseCustomTemplateId(rawTpl),
                    )
                }
            }
        }
        pages.sortBy { it.pageIndex }

        val images = mutableListOf<ImageBundle>()
        entries["images.txt"]?.toString(Charsets.UTF_8)?.lineSequence()?.forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("img|")) {
                val parts = trimmed.split("|")
                if (parts.size >= 9) {
                    val entryName = parts[3]
                    val bytes = entries["media/$entryName"] ?: return@forEach
                    images += ImageBundle(
                        id = parts[1],
                        pageId = parts[2],
                        entryName = entryName,
                        x = parts[4].toFloatOrNull() ?: 0f,
                        y = parts[5].toFloatOrNull() ?: 0f,
                        width = parts[6].toFloatOrNull() ?: 200f,
                        height = parts[7].toFloatOrNull() ?: 200f,
                        zOrder = parts[8].toIntOrNull() ?: 0,
                        fileBytes = bytes,
                        locked = if (parts.size >= 10) parts[9] == "1" else false,
                    )
                }
            }
        }

        val customTemplates = mutableListOf<CustomTemplateBundle>()
        entries["templates.txt"]?.toString(Charsets.UTF_8)?.lineSequence()?.forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("tpl|")) {
                val parts = trimmed.split("|")
                if (parts.size >= 5) {
                    val fileName = parts[3]
                    val bytes = entries["templates/$fileName"] ?: return@forEach
                    customTemplates += CustomTemplateBundle(
                        id = parts[1],
                        name = parts[2],
                        fileName = fileName,
                        isPdf = parts[4] == "1",
                        fileBytes = bytes,
                    )
                }
            }
        }

        val pdfBytes = entries["document.pdf"]

        return NotebookBundle(
            id = id,
            title = title,
            folderName = folderName,
            defaultTemplate = defaultTemplate,
            createdAt = createdAt,
            updatedAt = updatedAt,
            pages = pages,
            images = images,
            pdfBytes = pdfBytes,
            defaultCustomTemplateId = defaultCustomTemplateId,
            customTemplates = customTemplates,
        )
    }

    fun writeBytesToFile(bytes: ByteArray, dest: File) {
        dest.parentFile?.mkdirs()
        FileOutputStream(dest).use { it.write(bytes) }
    }

    private fun putEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(data)
        zos.closeEntry()
    }

    private fun escapeValue(v: String): String = v.replace("\\", "\\\\").replace("\n", "\\n")
    private fun unescapeValue(v: String): String = v.replace("\\n", "\n").replace("\\\\", "\\")
    private fun escapePipe(v: String): String = v.replace("|", "_").replace("\n", "")
}
