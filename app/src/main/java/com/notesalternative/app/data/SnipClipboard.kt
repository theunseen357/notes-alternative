package com.notesalternative.app.data

import java.io.File

/**
 * Holds the latest PDF snip so users can snip once from a PDF and paste across any notebook/page.
 */
object SnipClipboard {
    @Volatile
    var lastSnipFilePath: String? = null
        private set

    fun setSnip(filePath: String?) {
        lastSnipFilePath = filePath
    }

    fun getValidSnipFile(): File? {
        val path = lastSnipFilePath ?: return null
        val f = File(path)
        return if (f.exists() && f.length() > 0) f else null
    }
}
