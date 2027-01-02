package com.notesalternative.app.net

import android.content.Context
import android.net.Uri
import com.notesalternative.app.BuildConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Zero-dependency OAuth 2.0 + PKCE (`S256`) authentication manager for Google Drive (`drive.file` scope).
 *
 * Works seamlessly on Boox E-Ink tablets (even without Google Play Services) via two modes:
 *  - **Android Custom URI Scheme** (`com.notesalternative.app:/oauth2redirect`): requires ONLY an Android
 *    OAuth Client ID (with Custom URI Scheme enabled in Google Cloud Console) and ZERO client secret.
 *  - **Desktop Loopback** (`http://127.0.0.1:<ephemeralPort>/oauth2callback`): engaged automatically
 *    when the user supplies a Desktop OAuth Client Secret, catching the redirect in-app via an
 *    ephemeral localhost socket.
 *
 * Privacy guarantee: requests ONLY `https://www.googleapis.com/auth/drive.file`, which strictly
 * limits access to folders & files created by Notes Alternative.
 */
object GoogleDriveAuthManager {

    val APP_PACKAGE: String = BuildConfig.APPLICATION_ID
    const val APP_SIGNING_SHA1 = "3C:D0:FE:22:B2:44:38:A7:44:0F:C1:1C:23:75:7D:FD:95:D2:9F:66"
    val ANDROID_REDIRECT_URI: String = "${BuildConfig.APPLICATION_ID}:/oauth2redirect"
    const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"

    private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
    private const val REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke"

    private const val PREFS_NAME = "notes_alt_gdrive_sync"
    private const val KEY_CLIENT_ID = "oauth_client_id"
    private const val KEY_CLIENT_SECRET = "oauth_client_secret"
    private const val KEY_ACCESS_TOKEN = "access_token"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_EXPIRES_AT_MS = "expires_at_ms"
    private const val KEY_USER_EMAIL = "user_email"
    private const val KEY_PENDING_VERIFIER = "pending_pkce_verifier"
    private const val KEY_PENDING_STATE = "pending_oauth_state"
    private const val KEY_PENDING_REDIRECT = "pending_redirect_uri"
    private const val KEY_SYNC_NOTESALT = "sync_notesalt_enabled"
    private const val KEY_SYNC_PDF = "sync_pdf_enabled"
    private const val KEY_AUTO_SYNC_WIFI = "auto_sync_wifi_enabled"
    private const val KEY_LAST_SYNC_AT = "last_sync_at_ms"
    private const val KEY_LAST_SYNC_SUMMARY = "last_sync_summary"
    private const val KEY_ROOT_FOLDER_NAME = "drive_root_folder_name"

    private val secureRandom = SecureRandom()
    @Volatile
    private var activeLoopbackSocket: ServerSocket? = null

    data class OAuthCallbackParams(
        val code: String?,
        val state: String?,
        val error: String?,
    )

    data class DriveSettingsSnapshot(
        val clientId: String,
        val hasClientSecret: Boolean,
        val isConnected: Boolean,
        val connectedEmail: String?,
        val rootFolderName: String,
        val syncNotesaltEnabled: Boolean,
        val syncPdfEnabled: Boolean,
        val autoSyncWifiEnabled: Boolean,
        val lastSyncAtMs: Long,
        val lastSyncSummary: String?,
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSettingsSnapshot(context: Context): DriveSettingsSnapshot {
        val p = prefs(context)
        val refresh = p.getString(KEY_REFRESH_TOKEN, null)
        val access = p.getString(KEY_ACCESS_TOKEN, null)
        return DriveSettingsSnapshot(
            clientId = p.getString(KEY_CLIENT_ID, "").orEmpty().trim(),
            hasClientSecret = !p.getString(KEY_CLIENT_SECRET, "").isNullOrBlank(),
            isConnected = !refresh.isNullOrBlank() || !access.isNullOrBlank(),
            connectedEmail = p.getString(KEY_USER_EMAIL, null)?.takeIf { it.isNotBlank() },
            rootFolderName = p.getString(KEY_ROOT_FOLDER_NAME, "Notes Alternative")
                ?.takeIf { it.isNotBlank() } ?: "Notes Alternative",
            syncNotesaltEnabled = p.getBoolean(KEY_SYNC_NOTESALT, true),
            syncPdfEnabled = p.getBoolean(KEY_SYNC_PDF, true),
            autoSyncWifiEnabled = p.getBoolean(KEY_AUTO_SYNC_WIFI, false),
            lastSyncAtMs = p.getLong(KEY_LAST_SYNC_AT, 0L),
            lastSyncSummary = p.getString(KEY_LAST_SYNC_SUMMARY, null),
        )
    }

    fun saveClientCredentials(context: Context, clientId: String, clientSecret: String = "") {
        prefs(context).edit()
            .putString(KEY_CLIENT_ID, clientId.trim())
            .putString(KEY_CLIENT_SECRET, clientSecret.trim())
            .apply()
    }

    fun setSyncOptions(
        context: Context,
        syncNotesalt: Boolean? = null,
        syncPdf: Boolean? = null,
        autoSyncWifi: Boolean? = null,
        rootFolderName: String? = null,
    ) {
        val ed = prefs(context).edit()
        if (syncNotesalt != null) ed.putBoolean(KEY_SYNC_NOTESALT, syncNotesalt)
        if (syncPdf != null) ed.putBoolean(KEY_SYNC_PDF, syncPdf)
        if (autoSyncWifi != null) ed.putBoolean(KEY_AUTO_SYNC_WIFI, autoSyncWifi)
        if (!rootFolderName.isNullOrBlank()) ed.putString(KEY_ROOT_FOLDER_NAME, rootFolderName.trim())
        ed.apply()
    }

    fun recordSyncResult(context: Context, summary: String) {
        prefs(context).edit()
            .putLong(KEY_LAST_SYNC_AT, System.currentTimeMillis())
            .putString(KEY_LAST_SYNC_SUMMARY, summary)
            .apply()
    }

    fun getClientId(context: Context): String = prefs(context).getString(KEY_CLIENT_ID, "").orEmpty().trim()
    fun getClientSecret(context: Context): String = prefs(context).getString(KEY_CLIENT_SECRET, "").orEmpty().trim()

    fun isConnected(context: Context): Boolean {
        val p = prefs(context)
        return !p.getString(KEY_REFRESH_TOKEN, null).isNullOrBlank() ||
            !p.getString(KEY_ACCESS_TOKEN, null).isNullOrBlank()
    }

    // ---- Pure JVM-testable PKCE & OAuth URL helpers ----

    fun generateCodeVerifier(): String {
        val bytes = ByteArray(48)
        secureRandom.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    fun generateStateToken(): String {
        val bytes = ByteArray(24)
        secureRandom.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    fun computeCodeChallengeS256(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        return base64UrlNoPad(digest)
    }

    fun buildAuthorizationUrl(
        clientId: String,
        redirectUri: String,
        codeChallenge: String,
        state: String,
    ): String {
        fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
        return "$AUTH_ENDPOINT" +
            "?client_id=${enc(clientId.trim())}" +
            "&redirect_uri=${enc(redirectUri)}" +
            "&response_type=code" +
            "&scope=${enc(DRIVE_FILE_SCOPE)}" +
            "&code_challenge=${enc(codeChallenge)}" +
            "&code_challenge_method=S256" +
            "&state=${enc(state)}" +
            "&access_type=offline" +
            "&prompt=consent"
    }

    fun parseOAuthQueryString(rawQuery: String?): OAuthCallbackParams {
        if (rawQuery.isNullOrBlank()) return OAuthCallbackParams(null, null, null)
        var code: String? = null
        var state: String? = null
        var error: String? = null
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
            val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
            when (k) {
                "code" -> code = v
                "state" -> state = v
                "error" -> error = v
            }
        }
        return OAuthCallbackParams(code, state, error)
    }

    /**
     * Prepares PKCE state and returns the Google OAuth browser URL for Android Custom URI Scheme
     * (`com.notesalternative.app:/oauth2redirect`) sign-in.
     */
    fun beginAndroidSchemeSignIn(context: Context): String {
        val clientId = getClientId(context)
        require(clientId.isNotBlank()) { "Enter your Google OAuth Client ID first" }
        val verifier = generateCodeVerifier()
        val state = generateStateToken()
        val challenge = computeCodeChallengeS256(verifier)
        prefs(context).edit()
            .putString(KEY_PENDING_VERIFIER, verifier)
            .putString(KEY_PENDING_STATE, state)
            .putString(KEY_PENDING_REDIRECT, ANDROID_REDIRECT_URI)
            .apply()
        return buildAuthorizationUrl(clientId, ANDROID_REDIRECT_URI, challenge, state)
    }

    /**
     * Starts an ephemeral localhost-only (`127.0.0.1`) OAuth loopback listener for Desktop OAuth
     * Client IDs, returning the Google OAuth URL to open in the browser. Invokes [onFinished]
     * once the browser completes the sign-in redirect and token exchange finishes.
     */
    fun beginLoopbackSignIn(
        context: Context,
        onFinished: (Result<String>) -> Unit,
    ): String {
        val clientId = getClientId(context)
        require(clientId.isNotBlank()) { "Enter your Google OAuth Client ID first" }
        stopActiveLoopback()

        val ss = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply {
            reuseAddress = true
            soTimeout = 180_000
        }
        activeLoopbackSocket = ss
        val redirectUri = "http://127.0.0.1:${ss.localPort}/oauth2callback"
        val verifier = generateCodeVerifier()
        val state = generateStateToken()
        val challenge = computeCodeChallengeS256(verifier)
        prefs(context).edit()
            .putString(KEY_PENDING_VERIFIER, verifier)
            .putString(KEY_PENDING_STATE, state)
            .putString(KEY_PENDING_REDIRECT, redirectUri)
            .apply()

        val appCtx = context.applicationContext
        Thread({
            try {
                val client = ss.accept()
                client.use { sock ->
                    sock.soTimeout = 10_000
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                    val reqLine = reader.readLine().orEmpty()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val path = reqLine.split(' ').getOrNull(1).orEmpty()
                    val query = path.substringAfter('?', "")
                    val parsed = parseOAuthQueryString(query)
                    val result = runCatching { completeSignInFromParams(appCtx, parsed) }
                    val html = if (result.isSuccess) {
                        "<html><body style='font-family:sans-serif;text-align:center;padding:40px'>" +
                            "<h2>Connected to Google Drive</h2>" +
                            "<p>You can close this tab and return to Notes Alternative.</p></body></html>"
                    } else {
                        "<html><body style='font-family:sans-serif;text-align:center;padding:40px'>" +
                            "<h2>Sign-In Error</h2><p>${result.exceptionOrNull()?.message ?: "Unknown error"}</p></body></html>"
                    }
                    val body = html.toByteArray(StandardCharsets.UTF_8)
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().write(resp.toByteArray(StandardCharsets.US_ASCII))
                    sock.getOutputStream().write(body)
                    sock.getOutputStream().flush()
                    onFinished(result)
                }
            } catch (_: SocketException) {
                // Closed intentionally
            } catch (t: Throwable) {
                onFinished(Result.failure(t))
            } finally {
                runCatching { ss.close() }
                if (activeLoopbackSocket === ss) activeLoopbackSocket = null
            }
        }, "NotesAlt-DriveOAuthLoopback").apply {
            isDaemon = true
            start()
        }

        return buildAuthorizationUrl(clientId, redirectUri, challenge, state)
    }

    fun stopActiveLoopback() {
        runCatching { activeLoopbackSocket?.close() }
        activeLoopbackSocket = null
    }

    fun isOAuthRedirectUri(uri: Uri?): Boolean {
        if (uri == null) return false
        if (uri.scheme != APP_PACKAGE) return false
        val path = uri.path.orEmpty()
        val ssp = uri.schemeSpecificPart.orEmpty()
        return path.startsWith("/oauth2redirect") ||
            uri.host == "oauth2redirect" ||
            ssp.startsWith("/oauth2redirect") ||
            ssp.startsWith("//oauth2redirect")
    }

    /**
     * Pure JVM-testable helper to extract the raw query string from either a standard hierarchical
     * URI (`encodedQuery`) or an opaque scheme-specific part (`encodedSchemeSpecificPart`).
     */
    fun extractRawQueryFromRedirect(encodedQuery: String?, encodedSchemeSpecificPart: String?): String? {
        if (!encodedQuery.isNullOrBlank()) return encodedQuery
        val ssp = encodedSchemeSpecificPart ?: return null
        val qIdx = ssp.indexOf('?')
        return if (qIdx >= 0 && qIdx + 1 < ssp.length) ssp.substring(qIdx + 1) else null
    }

    /**
     * Completes an Android Custom URI Scheme callback (`com.notesalternative.app:/oauth2redirect?code=...`)
     * on a background thread, returning the connected user's email address (or `"Connected"`).
     */
    fun completeSignInFromUri(context: Context, uri: Uri): String {
        val rawQuery = extractRawQueryFromRedirect(uri.encodedQuery, uri.encodedSchemeSpecificPart)
        val parsed = parseOAuthQueryString(rawQuery)
        return completeSignInFromParams(context, parsed)
    }

    private fun completeSignInFromParams(context: Context, params: OAuthCallbackParams): String {
        if (!params.error.isNullOrBlank()) {
            throw IllegalStateException("Google OAuth declined: ${params.error}")
        }
        val code = params.code?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Missing OAuth authorization code")
        val p = prefs(context)
        val expectedState = p.getString(KEY_PENDING_STATE, null)
        if (!expectedState.isNullOrBlank() && params.state != expectedState) {
            throw IllegalStateException("OAuth state mismatch — please try signing in again")
        }
        val verifier = p.getString(KEY_PENDING_VERIFIER, null)
            ?: throw IllegalStateException("Missing PKCE verifier — please start sign-in again")
        val redirectUri = p.getString(KEY_PENDING_REDIRECT, ANDROID_REDIRECT_URI) ?: ANDROID_REDIRECT_URI
        val clientId = getClientId(context)
        val clientSecret = getClientSecret(context)

        val formParams = LinkedHashMap<String, String>().apply {
            put("client_id", clientId)
            if (clientSecret.isNotBlank()) put("client_secret", clientSecret)
            put("code", code)
            put("code_verifier", verifier)
            put("grant_type", "authorization_code")
            put("redirect_uri", redirectUri)
        }
        val json = postFormForJson(TOKEN_ENDPOINT, formParams)
        val accessToken = json.optString("access_token").takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("No access_token returned by Google")
        val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }
            ?: p.getString(KEY_REFRESH_TOKEN, null)
        val expiresInSec = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
        val expiresAtMs = System.currentTimeMillis() + expiresInSec * 1000L

        val email = runCatching { GoogleDriveApiClient.fetchUserEmail(accessToken) }.getOrNull()
        p.edit()
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .apply { if (!refreshToken.isNullOrBlank()) putString(KEY_REFRESH_TOKEN, refreshToken) }
            .putLong(KEY_EXPIRES_AT_MS, expiresAtMs)
            .putString(KEY_USER_EMAIL, email ?: "Google Drive Account")
            .remove(KEY_PENDING_VERIFIER)
            .remove(KEY_PENDING_STATE)
            .remove(KEY_PENDING_REDIRECT)
            .apply()
        return email ?: "Google Drive Account"
    }

    /**
     * Returns a valid non-expired OAuth access token, transparently refreshing via `refresh_token`
     * when needed. Must be called off the main thread.
     */
    @Synchronized
    fun getValidAccessToken(context: Context): String {
        val p = prefs(context)
        val cached = p.getString(KEY_ACCESS_TOKEN, null)
        val expiresAt = p.getLong(KEY_EXPIRES_AT_MS, 0L)
        if (!cached.isNullOrBlank() && System.currentTimeMillis() < expiresAt - 90_000L) {
            return cached
        }
        val refreshToken = p.getString(KEY_REFRESH_TOKEN, null)
            ?: throw IllegalStateException("Google Drive session expired — please sign in again")
        val clientId = getClientId(context)
        val clientSecret = getClientSecret(context)
        require(clientId.isNotBlank()) { "Google OAuth Client ID is not configured" }

        val formParams = LinkedHashMap<String, String>().apply {
            put("client_id", clientId)
            if (clientSecret.isNotBlank()) put("client_secret", clientSecret)
            put("refresh_token", refreshToken)
            put("grant_type", "refresh_token")
        }
        val json = postFormForJson(TOKEN_ENDPOINT, formParams)
        val newAccess = json.optString("access_token").takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Failed to refresh Google Drive access token")
        val expiresInSec = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
        p.edit()
            .putString(KEY_ACCESS_TOKEN, newAccess)
            .putLong(KEY_EXPIRES_AT_MS, System.currentTimeMillis() + expiresInSec * 1000L)
            .apply()
        return newAccess
    }

    fun disconnect(context: Context) {
        stopActiveLoopback()
        val p = prefs(context)
        val tokenToRevoke = p.getString(KEY_REFRESH_TOKEN, null) ?: p.getString(KEY_ACCESS_TOKEN, null)
        if (!tokenToRevoke.isNullOrBlank()) {
            Thread {
                runCatching {
                    val conn = (URL("$REVOKE_ENDPOINT?token=${URLEncoder.encode(tokenToRevoke, "UTF-8")}")
                        .openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 8_000
                        readTimeout = 8_000
                    }
                    conn.responseCode
                    conn.disconnect()
                }
            }.start()
        }
        p.edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_EXPIRES_AT_MS)
            .remove(KEY_USER_EMAIL)
            .remove(KEY_PENDING_VERIFIER)
            .remove(KEY_PENDING_STATE)
            .remove(KEY_PENDING_REDIRECT)
            .apply()
    }

    private fun postFormForJson(endpoint: String, params: Map<String, String>): JSONObject {
        val body = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }.toByteArray(StandardCharsets.UTF_8)

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept", "application/json")
        }
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val errMsg = runCatching {
                    val errJson = JSONObject(text)
                    errJson.optString("error_description")
                        .ifBlank { errJson.optString("error") }
                }.getOrNull().orEmpty().ifBlank { "HTTP $code" }
                throw IllegalStateException("Google OAuth failed: $errMsg")
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun base64UrlNoPad(bytes: ByteArray): String {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
