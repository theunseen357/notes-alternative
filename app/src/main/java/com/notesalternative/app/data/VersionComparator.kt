package com.notesalternative.app.data

/**
 * Numeric version comparator supporting 0.X sequences such as 0.1 < 0.4 < 0.11 < 0.103
 * as well as optional leading "v" prefixes (e.g. GitHub Release tags "v0.11").
 */
object VersionComparator {

    fun normalizeDisplayTag(raw: String): String {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        return cleaned.ifEmpty { "0.0" }
    }

    fun parse(raw: String): List<Int> {
        val core = normalizeDisplayTag(raw)
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (core.isEmpty()) return listOf(0)
        return core.split('.').map { part ->
            part.filter { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    /**
     * Returns > 0 if [a] is newer than [b], 0 if equal, < 0 if [a] is older than [b].
     */
    fun compare(a: String, b: String): Int {
        val pa = parse(a)
        val pb = parse(b)
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun isNewer(remoteVersion: String, currentVersion: String): Boolean {
        return compare(remoteVersion, currentVersion) > 0
    }
}
