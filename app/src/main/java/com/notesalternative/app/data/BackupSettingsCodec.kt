package com.notesalternative.app.data

import android.content.Context

/**
 * Pure Kotlin, zero-dependency JSON codec for portable App Settings backup & restore inside
 * full-library `backup.zip` archives (`settings/preferences.json`).
 *
 * Security & portability guarantees:
 *  - Strictly allow-lists ONLY non-secret user preference stores (UI prefs, Editor/Side-Rail pen
 *    slots & tool settings, Page Overview grid columns, and portable boolean storage toggles).
 *  - NEVER exports OAuth tokens / Google Drive credentials (`notes_alt_gdrive_sync`), sync state,
 *    or device-bound Android SAF folder permission URIs (`*_uri`).
 *  - Preserves exact Android `SharedPreferences` value types (`Boolean`, `Int`, `Long`, `Float`,
 *    `String`, `Set<String>`) across JSON round-trips.
 */
object BackupSettingsCodec {

    const val ENTRY_NAME = "settings/preferences.json"
    const val FORMAT_VERSION = 1

    const val STORE_UI = "inkcraft_ui_prefs"
    const val STORE_EDITOR = "inkcraft_onyx_prefs"
    const val STORE_PAGE_OVERVIEW = "inkcraft_page_overview_prefs"
    const val STORE_STORAGE = "inkcraft_storage_prefs"

    val FULL_BACKUP_STORES: List<String> = listOf(
        STORE_UI,
        STORE_EDITOR,
        STORE_PAGE_OVERVIEW,
    )

    private val EXCLUDED_KEYS_BY_STORE: Map<String, Set<String>> = mapOf(
        STORE_UI to setOf("measured_canvas_width_px", "measured_canvas_height_px"),
    )

    private val PARTIAL_ALLOWED_KEYS_BY_STORE: Map<String, Set<String>> = mapOf(
        STORE_STORAGE to setOf("auto_export_pdf_on_save", "upload_zip_backup_to_drive"),
    )

    sealed class PrefValue {
        data class BoolVal(val v: Boolean) : PrefValue()
        data class IntVal(val v: Int) : PrefValue()
        data class LongVal(val v: Long) : PrefValue()
        data class FloatVal(val v: Float) : PrefValue()
        data class StringVal(val v: String) : PrefValue()
        data class StringSetVal(val v: Set<String>) : PrefValue()
    }

    fun collectPortableSettings(context: Context): Map<String, Map<String, PrefValue>> {
        val appCtx = context.applicationContext
        val result = LinkedHashMap<String, Map<String, PrefValue>>()

        for (store in FULL_BACKUP_STORES) {
            val excluded = EXCLUDED_KEYS_BY_STORE[store].orEmpty()
            val rawAll = appCtx.getSharedPreferences(store, Context.MODE_PRIVATE).all
            val entries = LinkedHashMap<String, PrefValue>()
            for ((k, v) in rawAll) {
                if (k in excluded) continue
                toPrefValue(v)?.let { entries[k] = it }
            }
            if (entries.isNotEmpty()) {
                result[store] = entries
            }
        }

        for ((store, allowedKeys) in PARTIAL_ALLOWED_KEYS_BY_STORE) {
            val rawAll = appCtx.getSharedPreferences(store, Context.MODE_PRIVATE).all
            val entries = LinkedHashMap<String, PrefValue>()
            for (k in allowedKeys) {
                if (rawAll.containsKey(k)) {
                    toPrefValue(rawAll[k])?.let { entries[k] = it }
                }
            }
            if (entries.isNotEmpty()) {
                result[store] = entries
            }
        }

        return result
    }

    /**
     * Applies deserialized portable settings synchronously (`.commit()`) onto the target device,
     * strictly ignoring any non-allow-listed stores or keys. Returns the total count of restored keys.
     */
    fun applyPortableSettings(
        context: Context,
        stores: Map<String, Map<String, PrefValue>>,
    ): Int {
        val appCtx = context.applicationContext
        var restoredKeys = 0

        for (store in FULL_BACKUP_STORES) {
            val entries = stores[store] ?: continue
            val excluded = EXCLUDED_KEYS_BY_STORE[store].orEmpty()
            val editor = appCtx.getSharedPreferences(store, Context.MODE_PRIVATE).edit()
            editor.clear()
            for ((k, pv) in entries) {
                if (k in excluded) continue
                putPrefValue(editor, k, pv)
                restoredKeys++
            }
            editor.commit()
        }

        for ((store, allowedKeys) in PARTIAL_ALLOWED_KEYS_BY_STORE) {
            val entries = stores[store] ?: continue
            val editor = appCtx.getSharedPreferences(store, Context.MODE_PRIVATE).edit()
            var wroteAny = false
            for ((k, pv) in entries) {
                if (k !in allowedKeys) continue
                putPrefValue(editor, k, pv)
                restoredKeys++
                wroteAny = true
            }
            if (wroteAny) {
                editor.commit()
            }
        }

        return restoredKeys
    }

    private fun toPrefValue(raw: Any?): PrefValue? = when (raw) {
        is Boolean -> PrefValue.BoolVal(raw)
        is Int -> PrefValue.IntVal(raw)
        is Long -> PrefValue.LongVal(raw)
        is Float -> if (raw.isFinite()) PrefValue.FloatVal(raw) else null
        is String -> PrefValue.StringVal(raw)
        is Set<*> -> PrefValue.StringSetVal(raw.mapNotNull { it as? String }.toSet())
        else -> null
    }

    private fun putPrefValue(
        editor: android.content.SharedPreferences.Editor,
        key: String,
        value: PrefValue,
    ) {
        when (value) {
            is PrefValue.BoolVal -> editor.putBoolean(key, value.v)
            is PrefValue.IntVal -> editor.putInt(key, value.v)
            is PrefValue.LongVal -> editor.putLong(key, value.v)
            is PrefValue.FloatVal -> if (value.v.isFinite()) editor.putFloat(key, value.v)
            is PrefValue.StringVal -> editor.putString(key, value.v)
            is PrefValue.StringSetVal -> editor.putStringSet(key, LinkedHashSet(value.v))
        }
    }

    // ---- Pure Kotlin JSON Serializer & Parser (100% JVM unit-testable) ----

    fun serialize(stores: Map<String, Map<String, PrefValue>>): String {
        val sb = StringBuilder(2048)
        sb.append("{\"version\":").append(FORMAT_VERSION).append(",\"stores\":{")
        var firstStore = true
        for ((storeName, entries) in stores) {
            if (!firstStore) sb.append(',')
            firstStore = false
            appendJsonString(sb, storeName)
            sb.append(":{")
            var firstKey = true
            for ((k, pv) in entries) {
                if (!firstKey) sb.append(',')
                firstKey = false
                appendJsonString(sb, k)
                sb.append(':')
                when (pv) {
                    is PrefValue.BoolVal -> sb.append("{\"t\":\"b\",\"v\":").append(pv.v).append('}')
                    is PrefValue.IntVal -> sb.append("{\"t\":\"i\",\"v\":").append(pv.v).append('}')
                    is PrefValue.LongVal -> sb.append("{\"t\":\"l\",\"v\":").append(pv.v).append('}')
                    is PrefValue.FloatVal -> sb.append("{\"t\":\"f\",\"v\":").append(pv.v).append('}')
                    is PrefValue.StringVal -> {
                        sb.append("{\"t\":\"s\",\"v\":")
                        appendJsonString(sb, pv.v)
                        sb.append('}')
                    }
                    is PrefValue.StringSetVal -> {
                        sb.append("{\"t\":\"ss\",\"v\":[")
                        var firstItem = true
                        for (item in pv.v.sorted()) {
                            if (!firstItem) sb.append(',')
                            firstItem = false
                            appendJsonString(sb, item)
                        }
                        sb.append("]}")
                    }
                }
            }
            sb.append('}')
        }
        sb.append("}}")
        return sb.toString()
    }

    fun deserialize(json: String): Map<String, Map<String, PrefValue>> {
        val root = JsonReader(json).parseValue() as? Map<*, *> ?: return emptyMap()
        val storesObj = root["stores"] as? Map<*, *> ?: return emptyMap()
        val out = LinkedHashMap<String, Map<String, PrefValue>>()
        for ((sKey, sVal) in storesObj) {
            val storeName = sKey as? String ?: continue
            val entriesObj = sVal as? Map<*, *> ?: continue
            val entries = LinkedHashMap<String, PrefValue>()
            for ((kKey, kVal) in entriesObj) {
                val key = kKey as? String ?: continue
                val typed = kVal as? Map<*, *> ?: continue
                val typeTag = typed["t"] as? String ?: continue
                val rawVal = typed["v"]
                val parsed: PrefValue? = when (typeTag) {
                    "b" -> (rawVal as? Boolean)?.let { PrefValue.BoolVal(it) }
                    "i" -> (rawVal as? Number)?.toInt()?.let { PrefValue.IntVal(it) }
                    "l" -> (rawVal as? Number)?.toLong()?.let { PrefValue.LongVal(it) }
                    "f" -> (rawVal as? Number)?.toFloat()?.takeIf { it.isFinite() }?.let { PrefValue.FloatVal(it) }
                    "s" -> (rawVal as? String)?.let { PrefValue.StringVal(it) }
                    "ss" -> (rawVal as? List<*>)?.mapNotNull { it as? String }?.toSet()?.let { PrefValue.StringSetVal(it) }
                    else -> null
                }
                if (parsed != null) {
                    entries[key] = parsed
                }
            }
            if (entries.isNotEmpty()) {
                out[storeName] = entries
            }
        }
        return out
    }

    private fun appendJsonString(sb: StringBuilder, text: String) {
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format("\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class JsonReader(private val s: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (pos < s.length) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') break
                val key = parseString()
                skipWs()
                if (pos < s.length && s[pos] == ':') pos++
                map[key] = parseValue()
                skipWs()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                } else {
                    if (pos < s.length && s[pos] == '}') pos++
                    break
                }
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (pos < s.length) {
                list += parseValue()
                skipWs()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                } else {
                    if (pos < s.length && s[pos] == ']') pos++
                    break
                }
            }
            return list
        }

        private fun parseString(): String {
            pos++ // opening '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                if (c == '"') break
                if (c == '\\' && pos < s.length) {
                    when (val esc = s[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 <= s.length) {
                                val hex = s.substring(pos, pos + 4)
                                pos += 4
                                hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                            }
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun parseBoolean(): Boolean? {
            return when {
                s.startsWith("true", pos) -> {
                    pos += 4
                    true
                }
                s.startsWith("false", pos) -> {
                    pos += 5
                    false
                }
                else -> null
            }
        }

        private fun parseNull(): Any? {
            if (s.startsWith("null", pos)) pos += 4
            return null
        }

        private fun parseNumber(): Number? {
            val start = pos
            while (pos < s.length) {
                val c = s[pos]
                if (c in '0'..'9' || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++
                } else {
                    break
                }
            }
            val token = s.substring(start, pos)
            if (token.isEmpty()) return null
            return if (token.contains('.') || token.contains('e') || token.contains('E')) {
                token.toDoubleOrNull()
            } else {
                token.toLongOrNull()
            }
        }

        private fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }
    }
}
