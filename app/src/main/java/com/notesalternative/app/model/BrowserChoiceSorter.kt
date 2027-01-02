package com.notesalternative.app.model

/**
 * Pure JVM-testable helper that sorts installed Android browsers for the monochrome
 * link-chooser sheet so modern browsers (Chrome, Firefox, EinkBro, Brave, Edge, etc.)
 * appear above OEM fallback browsers such as Onyx NeoBrowser.
 */
object BrowserChoiceSorter {

    data class BrowserCandidate(
        val label: String,
        val packageName: String,
        val activityName: String,
        val isFrozen: Boolean = false,
    )

    private val PREFERRED_PACKAGE_PREFIXES = listOf(
        "com.android.chrome",
        "com.chrome.",
        "org.mozilla.firefox",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "org.mozilla.klar",
        "io.github.forkmaintainers.iceraven",
        "us.spotco.fennec",
        "info.plateaukao.einkbro",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.vivaldi.browser",
        "com.opera.",
        "com.kiwibrowser.",
        "com.duckduckgo.mobile.android",
        "com.sec.android.app.sbrowser",
        "org.cromite.",
        "org.bromite.",
    )

    private val DEPRIORITIZED_TOKENS = listOf(
        "neobrowser",
        "onyx",
        "boox",
        "webview",
    )

    @JvmStatic
    fun isDeprioritizedBrowser(candidate: BrowserCandidate): Boolean {
        val pkg = candidate.packageName.lowercase()
        val lbl = candidate.label.lowercase()
        return DEPRIORITIZED_TOKENS.any { token -> pkg.contains(token) || lbl.contains(token) }
    }

    @JvmStatic
    fun isPreferredBrowser(candidate: BrowserCandidate): Boolean {
        val pkg = candidate.packageName.lowercase()
        return PREFERRED_PACKAGE_PREFIXES.any { prefix -> pkg.startsWith(prefix) }
    }

    @JvmStatic
    fun deduplicateAndSort(candidates: List<BrowserCandidate>, ownPackageName: String = ""): List<BrowserCandidate> {
        val byPkg = LinkedHashMap<String, BrowserCandidate>()
        for (c in candidates) {
            if (c.packageName.isBlank() || c.packageName == ownPackageName) continue
            val existing = byPkg[c.packageName]
            if (existing == null || (existing.isFrozen && !c.isFrozen)) {
                byPkg[c.packageName] = c
            }
        }
        return byPkg.values.sortedWith(
            compareBy<BrowserCandidate>(
                {
                    when {
                        isDeprioritizedBrowser(it) -> 3
                        it.isFrozen -> 2
                        isPreferredBrowser(it) -> 0
                        else -> 1
                    }
                },
                { it.label.lowercase() },
                { it.packageName.lowercase() },
            ),
        )
    }

    @JvmStatic
    fun formatUrlPreview(url: String, maxChars: Int = 56): String {
        val stripped = url.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removeSuffix("/")
        if (stripped.length <= maxChars) return stripped
        return stripped.take((maxChars - 1).coerceAtLeast(12)) + "\u2026"
    }
}
