package com.notesalternative.app.net

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Lightweight, zero-dependency Google Drive REST API v3 client over standard `HttpsURLConnection`.
 * Supports nested folder-tree creation (`Notes Alternative/Notebooks/<Folder>/<Subfolder>/...`),
 * atomic multipart file create/update, recursive folder listing, and file downloads.
 */
object GoogleDriveApiClient {

    const val MIME_FOLDER = "application/vnd.google-apps.folder"
    const val MULTIPART_MAX_BYTES = 2 * 1024 * 1024
    private const val API_BASE = "https://www.googleapis.com/drive/v3"
    private const val UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"

    data class DriveRemoteFile(
        val id: String,
        val name: String,
        val mimeType: String,
        val relativeFolderPath: String?,
        val modifiedTimeIso: String?,
    )

    /** Escapes single quotes and backslashes for Drive v3 query strings (`name = '...'`). */
    fun escapeDriveQueryLiteral(raw: String): String {
        return raw.replace("\\", "\\\\").replace("'", "\\'")
    }

    /** Builds a spec-compliant RFC 2387 `multipart/related` body for Drive v3 uploads. */
    fun buildMultipartRelatedBody(
        metadataJson: String,
        mimeType: String,
        contentBytes: ByteArray,
        boundary: String,
    ): ByteArray {
        val baos = ByteArrayOutputStream(metadataJson.length + contentBytes.size + 256)
        fun writeAscii(s: String) = baos.write(s.toByteArray(StandardCharsets.UTF_8))
        writeAscii("--$boundary\r\n")
        writeAscii("Content-Type: application/json; charset=UTF-8\r\n\r\n")
        writeAscii(metadataJson)
        writeAscii("\r\n--$boundary\r\n")
        writeAscii("Content-Type: $mimeType\r\n\r\n")
        baos.write(contentBytes)
        writeAscii("\r\n--$boundary--\r\n")
        return baos.toByteArray()
    }

    fun fetchUserEmail(accessToken: String): String? {
        val json = getJson(accessToken, "$API_BASE/about?fields=user(emailAddress,displayName)")
        val user = json.optJSONObject("user") ?: return null
        return user.optString("emailAddress").takeIf { it.isNotBlank() }
            ?: user.optString("displayName").takeIf { it.isNotBlank() }
    }

    /**
     * Ensures a nested folder chain such as `["Notes Alternative", "Notebooks", "University", "EE"]`
     * exists in Google Drive, caching `(parentId, name) -> folderId` across calls.
     */
    fun ensureFolderPath(
        accessToken: String,
        segments: List<String>,
        folderCache: MutableMap<String, String>,
    ): String {
        var parentId = "root"
        for (rawSeg in segments) {
            val seg = rawSeg.trim()
            if (seg.isEmpty()) continue
            val cacheKey = "$parentId/$seg"
            val cached = folderCache[cacheKey]
            if (cached != null) {
                parentId = cached
                continue
            }
            val found = findChildByName(accessToken, parentId, seg, onlyFolder = true)
            val id = found ?: createFolder(accessToken, parentId, seg)
            folderCache[cacheKey] = id
            parentId = id
        }
        return parentId
    }

    /**
     * Strongly-consistent check (`GET /files/{id}`) verifying a cached Drive folder still exists
     * and has not been moved to Trash by the user.
     */
    fun isFolderAlive(accessToken: String, folderId: String): Boolean {
        if (folderId.isBlank()) return false
        return runCatching {
            val json = getJson(accessToken, "$API_BASE/files/${enc(folderId)}?fields=id,trashed,mimeType")
            json.optString("id") == folderId &&
                !json.optBoolean("trashed", false) &&
                json.optString("mimeType") == MIME_FOLDER
        }.getOrDefault(false)
    }

    /**
     * Builds the deterministic Drive v3 query URL for locating a direct child by exact name,
     * ordered oldest-first (`createdTime asc`) so repeated calls always pick the same canonical entry.
     */
    fun buildFindChildUrl(parentId: String, name: String, onlyFolder: Boolean): String {
        val escName = escapeDriveQueryLiteral(name)
        val escParent = escapeDriveQueryLiteral(parentId)
        val mimeFilter = if (onlyFolder) {
            " and mimeType = '$MIME_FOLDER'"
        } else {
            " and mimeType != '$MIME_FOLDER'"
        }
        val q = "name = '$escName' and '$escParent' in parents$mimeFilter and trashed = false"
        return "$API_BASE/files?q=${enc(q)}&orderBy=${enc("createdTime asc")}&fields=files(id,name)&pageSize=1&spaces=drive"
    }

    fun findChildByName(
        accessToken: String,
        parentId: String,
        name: String,
        onlyFolder: Boolean,
    ): String? {
        val url = buildFindChildUrl(parentId, name, onlyFolder)
        val json = getJson(accessToken, url)
        val files = json.optJSONArray("files") ?: return null
        return if (files.length() > 0) files.getJSONObject(0).optString("id").takeIf { it.isNotBlank() } else null
    }

    fun createFolder(accessToken: String, parentId: String, name: String): String {
        val meta = JSONObject().apply {
            put("name", name)
            put("mimeType", MIME_FOLDER)
            put("parents", JSONArray().put(parentId))
        }
        val resp = requestJson(
            method = "POST",
            accessToken = accessToken,
            url = "$API_BASE/files?fields=id",
            contentType = "application/json; charset=UTF-8",
            bodyBytes = meta.toString().toByteArray(StandardCharsets.UTF_8),
        )
        return resp.optString("id").takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Google Drive did not return created folder ID for $name")
    }

    /**
     * Creates or updates [fileName] inside [parentFolderId].
     * Uses fast 1-request `multipart/related` for small payloads (`<= 2 MB`) and automatically
     * switches to Google Drive's `resumable` upload protocol for larger payloads so files never
     * hit Drive's 5 MB multipart limit.
     */
    fun upsertFile(
        accessToken: String,
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        contentBytes: ByteArray,
    ): String {
        if (contentBytes.size > MULTIPART_MAX_BYTES) {
            return upsertStreamResumable(
                accessToken = accessToken,
                parentFolderId = parentFolderId,
                fileName = fileName,
                mimeType = mimeType,
                totalBytes = contentBytes.size.toLong(),
                openInput = { java.io.ByteArrayInputStream(contentBytes) },
                onBytesSent = null,
            )
        }
        val existingId = findChildByName(accessToken, parentFolderId, fileName, onlyFolder = false)
        val boundary = "notesalt_${System.nanoTime()}"
        val meta = JSONObject().apply {
            put("name", fileName)
            put("mimeType", mimeType)
            if (existingId == null) {
                put("parents", JSONArray().put(parentFolderId))
            }
        }
        val body = buildMultipartRelatedBody(meta.toString(), mimeType, contentBytes, boundary)
        val endpoint = if (existingId != null) {
            "$UPLOAD_BASE/files/${enc(existingId)}?uploadType=multipart&fields=id"
        } else {
            "$UPLOAD_BASE/files?uploadType=multipart&fields=id"
        }
        val method = if (existingId != null) "PATCH" else "POST"
        val resp = requestJson(
            method = method,
            accessToken = accessToken,
            url = endpoint,
            contentType = "multipart/related; boundary=$boundary",
            bodyBytes = body,
        )
        return resp.optString("id").takeIf { it.isNotBlank() } ?: (existingId ?: "")
    }

    /**
     * Streams an arbitrarily large local [file] (e.g. a multi-MB PDF or `backup.zip`) to Google Drive
     * using Drive v3's two-step `uploadType=resumable` protocol with a fixed 64 KB buffer in RAM.
     */
    fun upsertFileStreaming(
        accessToken: String,
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        file: File,
        onBytesSent: ((sent: Long, total: Long) -> Unit)? = null,
    ): String {
        return upsertStreamResumable(
            accessToken = accessToken,
            parentFolderId = parentFolderId,
            fileName = fileName,
            mimeType = mimeType,
            totalBytes = file.length(),
            openInput = { BufferedInputStream(FileInputStream(file), 64 * 1024) },
            onBytesSent = onBytesSent,
        )
    }

    private fun upsertStreamResumable(
        accessToken: String,
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        totalBytes: Long,
        openInput: () -> java.io.InputStream,
        onBytesSent: ((sent: Long, total: Long) -> Unit)? = null,
    ): String {
        val existingId = findChildByName(accessToken, parentFolderId, fileName, onlyFolder = false)
        val meta = JSONObject().apply {
            put("name", fileName)
            put("mimeType", mimeType)
            if (existingId == null) {
                put("parents", JSONArray().put(parentFolderId))
            }
        }
        val metaBytes = meta.toString().toByteArray(StandardCharsets.UTF_8)
        val initEndpoint = if (existingId != null) {
            "$UPLOAD_BASE/files/${enc(existingId)}?uploadType=resumable&fields=id"
        } else {
            "$UPLOAD_BASE/files?uploadType=resumable&fields=id"
        }

        // Step 1: Initiate resumable upload session
        val initConn = (URL(initEndpoint).openConnection() as HttpURLConnection).apply {
            if (existingId != null) {
                requestMethod = "POST"
                setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                requestMethod = "POST"
            }
            connectTimeout = 20_000
            readTimeout = 60_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("X-Upload-Content-Type", mimeType)
            setRequestProperty("X-Upload-Content-Length", totalBytes.toString())
        }
        val sessionUri = try {
            initConn.outputStream.use { it.write(metaBytes) }
            val code = initConn.responseCode
            if (code !in 200..299) {
                val errText = initConn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                val msg = runCatching {
                    JSONObject(errText).optJSONObject("error")?.optString("message")
                }.getOrNull().orEmpty().ifBlank { "HTTP $code" }
                throw IllegalStateException("Google Drive upload init failed: $msg")
            }
            initConn.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Google Drive did not return resumable upload Location")
        } finally {
            initConn.disconnect()
        }

        // Step 2: Stream bytes directly without buffering the whole file in RAM
        val putConn = (URL(sessionUri).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = 25_000
            readTimeout = 180_000
            doOutput = true
            setFixedLengthStreamingMode(totalBytes)
            setRequestProperty("Content-Type", mimeType)
        }
        try {
            putConn.outputStream.use { out ->
                openInput().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var sent = 0L
                    var lastReported = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        sent += read
                        if (sent - lastReported >= 256 * 1024L || sent == totalBytes) {
                            lastReported = sent
                            onBytesSent?.invoke(sent, totalBytes)
                        }
                    }
                    out.flush()
                }
            }
            val code = putConn.responseCode
            val stream = if (code in 200..299) putConn.inputStream else putConn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val msg = runCatching {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                }.getOrNull().orEmpty().ifBlank { "HTTP $code" }
                throw IllegalStateException("Google Drive upload failed: $msg")
            }
            val resp = if (text.isBlank()) JSONObject() else JSONObject(text)
            return resp.optString("id").takeIf { it.isNotBlank() } ?: (existingId ?: "")
        } finally {
            putConn.disconnect()
        }
    }

    /**
     * Recursively lists all non-folder files under [folderId], preserving each file's nested
     * relative folder path (e.g. `"University/EE"`).
     */
    fun listFilesRecursive(
        accessToken: String,
        folderId: String,
        relativePrefix: String = "",
        maxDepth: Int = 8,
    ): List<DriveRemoteFile> {
        if (maxDepth <= 0) return emptyList()
        val out = ArrayList<DriveRemoteFile>()
        val subFolders = ArrayList<Pair<String, String>>()
        val escParent = escapeDriveQueryLiteral(folderId)
        val q = "'$escParent' in parents and trashed = false"

        var pageToken: String? = null
        do {
            val tokenParam = if (!pageToken.isNullOrBlank()) "&pageToken=${enc(pageToken)}" else ""
            val url = "$API_BASE/files?q=${enc(q)}&fields=nextPageToken,files(id,name,mimeType,modifiedTime)&pageSize=200$tokenParam"
            val json = getJson(accessToken, url)
            val files = json.optJSONArray("files")
            if (files != null) {
                for (i in 0 until files.length()) {
                    val obj = files.getJSONObject(i)
                    val id = obj.optString("id")
                    val name = obj.optString("name")
                    val mime = obj.optString("mimeType")
                    val mod = obj.optString("modifiedTime").takeIf { it.isNotBlank() }
                    if (id.isBlank() || name.isBlank()) continue
                    if (mime == MIME_FOLDER) {
                        val nextPrefix = if (relativePrefix.isEmpty()) name else "$relativePrefix/$name"
                        subFolders += id to nextPrefix
                    } else {
                        out += DriveRemoteFile(
                            id = id,
                            name = name,
                            mimeType = mime,
                            relativeFolderPath = relativePrefix.ifBlank { null },
                            modifiedTimeIso = mod,
                        )
                    }
                }
            }
            pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (!pageToken.isNullOrBlank())

        for ((subId, subPath) in subFolders) {
            out += listFilesRecursive(accessToken, subId, subPath, maxDepth - 1)
        }
        return out
    }

    fun downloadFileBytes(accessToken: String, fileId: String): ByteArray {
        val conn = (URL("$API_BASE/files/${enc(fileId)}?alt=media").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Google Drive download failed (HTTP $code): ${err.take(180)}")
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun getJson(accessToken: String, url: String): JSONObject {
        return requestJson("GET", accessToken, url, null, null)
    }

    private fun requestJson(
        method: String,
        accessToken: String,
        url: String,
        contentType: String?,
        bodyBytes: ByteArray?,
    ): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            // Standard HttpURLConnection on Android API 26+ supports PATCH via X-HTTP-Method-Override if needed
            if (method == "PATCH") {
                requestMethod = "POST"
                setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                requestMethod = method
            }
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
            if (contentType != null) {
                setRequestProperty("Content-Type", contentType)
            }
            if (bodyBytes != null) {
                doOutput = true
            }
        }
        try {
            if (bodyBytes != null) {
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val msg = runCatching {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                }.getOrNull().orEmpty().ifBlank { "HTTP $code" }
                throw IllegalStateException("Google Drive API error: $msg")
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")
}
