package com.notesalternative.app.model

import java.io.ByteArrayOutputStream

/**
 * Cleans raw imported PDF filenames from Moodle Mobile, web browsers, and Android Downloads:
 *  - UTF-8 percent-decoding (`%D7%...`, `%20`) without destroying literal `+` tokens like `C++`.
 *  - Converts Moodle URL `+` word separators and underscores into crisp spaces while keeping `C++` / `A+`.
 *  - Strips Moodle filepool MD5/SHA hex hashes, UUIDs, random alphanumeric cache tokens, and
 *    10+ digit Unix/Moodle numeric IDs from filename prefixes or suffixes while preserving years
 *    (e.g. `2026`), course numbers (`371.1.0341`), and normal words (`Tutorial2026`).
 */
object PdfTitleCleaner {

    private val UUID_REGEX = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
    )
    private val TRAILING_DUP_COUNTER_REGEX = Regex("\\s*\\(\\d{1,3}\\)$")
    private val TRAILING_UUID_REGEX = Regex(
        "[\\s_\\-.]+[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
    )
    private val LEADING_UUID_REGEX = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}[\\s_\\-.]+",
    )
    private val TRAILING_BRACKETED_TOKEN_REGEX = Regex("[\\s_\\-.]*[\\[(]([0-9A-Za-z_-]{8,})[\\])]$")
    private val TRAILING_TOKEN_REGEX = Regex("[\\s_\\-.]+([0-9A-Za-z]{8,})$")
    private val LEADING_TOKEN_REGEX = Regex("^([0-9A-Za-z]{8,})[\\s_\\-.]+")
    private val SINGLE_PLUS_BETWEEN_WORDS_REGEX = Regex("(?<=[^\\s+])\\+(?=[^\\s+])")
    private val MULTI_SPACE_REGEX = Regex("\\s{2,}")

    fun cleanImportedPdfTitle(rawName: String?): String {
        if (rawName.isNullOrBlank()) return "PDF Document"

        var base = rawName.trim()
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()

        // Decode up to 2 passes for double-encoded Moodle URLs (%25D7%25...)
        repeat(2) {
            val decoded = percentDecodeUtf8(base)
            if (decoded == base) return@repeat
            base = decoded
        }

        // Strip .pdf extension (case-insensitive)
        if (base.endsWith(".pdf", ignoreCase = true)) {
            base = base.dropLast(4).trim()
        }
        if (base.isEmpty()) return "PDF Document"

        val fallback = base
        var cleaned = base

        // Loop to strip chained cache prefixes/suffixes (e.g. "<name>_1798364002910_c3563439 (1)")
        var changed = true
        var guard = 0
        while (changed && guard < 8) {
            guard++
            changed = false

            // Temporarily peel a trailing "(1)" duplicate counter ONLY if a gibberish token precedes it
            val dupMatch = TRAILING_DUP_COUNTER_REGEX.find(cleaned)
            if (dupMatch != null) {
                val withoutDup = cleaned.substring(0, dupMatch.range.first)
                val strippedWithoutDup = stripOneEdgeGibberish(withoutDup)
                if (strippedWithoutDup != null && strippedWithoutDup.isNotBlank()) {
                    cleaned = strippedWithoutDup
                    changed = true
                    continue
                }
            }

            val next = stripOneEdgeGibberish(cleaned)
            if (next != null && next.isNotBlank()) {
                cleaned = next
                changed = true
            }
        }

        // Convert Moodle '+' word separators (preserving C++ and A+) and '_' into spaces
        cleaned = SINGLE_PLUS_BETWEEN_WORDS_REGEX.replace(cleaned, " ")
        cleaned = cleaned.replace('_', ' ')
        cleaned = MULTI_SPACE_REGEX.replace(cleaned, " ")
        cleaned = cleaned.trim(' ', '-', '.', '_', '+')

        return cleaned.ifBlank {
            SINGLE_PLUS_BETWEEN_WORDS_REGEX.replace(fallback, " ")
                .replace('_', ' ')
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .ifBlank { "PDF Document" }
        }
    }

    private fun stripOneEdgeGibberish(input: String): String? {
        TRAILING_UUID_REGEX.find(input)?.let { m ->
            val candidate = input.substring(0, m.range.first).trimEnd(' ', '_', '-', '.')
            if (candidate.isNotBlank()) return candidate
        }
        LEADING_UUID_REGEX.find(input)?.let { m ->
            val candidate = input.substring(m.range.last + 1).trimStart(' ', '_', '-', '.')
            if (candidate.isNotBlank()) return candidate
        }
        TRAILING_BRACKETED_TOKEN_REGEX.find(input)?.let { m ->
            val token = m.groupValues[1]
            if (isGibberishToken(token)) {
                val candidate = input.substring(0, m.range.first).trimEnd(' ', '_', '-', '.')
                if (candidate.isNotBlank()) return candidate
            }
        }
        TRAILING_TOKEN_REGEX.find(input)?.let { m ->
            val token = m.groupValues[1]
            if (isGibberishToken(token)) {
                val candidate = input.substring(0, m.range.first).trimEnd(' ', '_', '-', '.')
                if (candidate.isNotBlank()) return candidate
            }
        }
        LEADING_TOKEN_REGEX.find(input)?.let { m ->
            val token = m.groupValues[1]
            if (isGibberishToken(token)) {
                val candidate = input.substring(m.range.last + 1).trimStart(' ', '_', '-', '.')
                if (candidate.isNotBlank()) return candidate
            }
        }
        return null
    }

    internal fun isGibberishToken(token: String): Boolean {
        if (token.length < 8) return false
        if (UUID_REGEX.matches(token)) return true

        // 10+ pure digits = Unix timestamp / Moodle internal file ID (preserves 4-digit years & 8-digit YYYYMMDD dates)
        if (token.length >= 10 && token.all { it in '0'..'9' }) {
            return true
        }

        val isPureHex = token.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        var digits = 0
        var letters = 0
        var transitions = 0
        var prevIsDigit: Boolean? = null

        for (ch in token) {
            val isDigit = ch in '0'..'9'
            val isLetter = (ch in 'a'..'z') || (ch in 'A'..'Z')
            if (isDigit) digits++
            if (isLetter) letters++
            if (prevIsDigit != null && prevIsDigit != isDigit) {
                transitions++
            }
            prevIsDigit = isDigit
        }

        // Long hex hash (MD5=32, SHA1=40, SHA256=64, truncated >=16 hex chars)
        if (isPureHex && token.length >= 16) {
            return true
        }
        // Shorter hex hash (8..15 hex chars): either interleaved letters & digits (transitions >= 2,
        // e.g. d80a9659, 9c9d2608) or heavy hex-digit ID (digits >= 5, e.g. c3563439) so word+year
        // tokens like "cafe2026" (4 digits, 1 transition) are never falsely stripped.
        if (isPureHex && digits >= 2 && letters >= 1 && (transitions >= 2 || digits >= 5)) {
            return true
        }
        // General random alphanumeric cache token (>=10 chars, mixed digits & letters with >=4 transitions,
        // so normal names like "Tutorial2026" (1 transition) or "CS2026Fall" (2 transitions) are NEVER stripped)
        if (token.length >= 10 && digits >= 3 && letters >= 3 && transitions >= 4) {
            return true
        }
        return false
    }

    /**
     * Decodes UTF-8 `%XX` sequences while leaving literal `+` untouched.
     */
    internal fun percentDecodeUtf8(input: String): String {
        if ('%' !in input) return input
        val out = StringBuilder(input.length)
        val byteBuf = ByteArrayOutputStream()
        var i = 0
        val n = input.length

        fun flushBytes() {
            if (byteBuf.size() > 0) {
                out.append(byteBuf.toString(Charsets.UTF_8.name()))
                byteBuf.reset()
            }
        }

        while (i < n) {
            val ch = input[i]
            if (ch == '%' && i + 2 < n) {
                val hi = hexDigit(input[i + 1])
                val lo = hexDigit(input[i + 2])
                if (hi >= 0 && lo >= 0) {
                    byteBuf.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            flushBytes()
            out.append(ch)
            i++
        }
        flushBytes()
        return out.toString()
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
