package com.notesalternative.app.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.notesalternative.app.BuildConfig
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Battery-friendly GitHub Releases OTA updater for Notes Alternative:
 *  - Zero background services or wake locks.
 *  - Checks at most once every 12 hours when opening Library on an active network, or on manual tap.
 *  - Compares 0.X versions numerically (0.1 < 0.4 < 0.11 < 0.103).
 *  - Downloads the signed APK asset directly and launches Android's in-place package installer.
 */
object AppUpdateManager {

    private const val PREFS_NAME = "inkcraft_updater_prefs"
    private const val KEY_GITHUB_REPO = "github_repo_slug"
    private const val KEY_LAST_CHECK_MS = "last_auto_check_ms"
    private const val AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L

    private const val LEGACY_GITHUB_REPO = "theunseen357/inkcraft"
    const val DEFAULT_GITHUB_REPO = "theunseen357/notes-alternative"

    data class ReleaseInfo(
        val versionName: String,
        val tagName: String,
        val title: String,
        val releaseNotes: String,
        val apkDownloadUrl: String,
        val apkFileName: String,
        val apkSizeBytes: Long,
        val htmlUrl: String,
    )

    sealed class CheckResult {
        data class UpdateAvailable(val release: ReleaseInfo) : CheckResult()
        data class UpToDate(val currentVersion: String, val latestVersion: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    internal fun resolveMigratedRepo(raw: String?): String {
        val clean = sanitizeRepoSlug(raw) ?: return DEFAULT_GITHUB_REPO
        return if (clean.equals(LEGACY_GITHUB_REPO, ignoreCase = true)) {
            DEFAULT_GITHUB_REPO
        } else {
            clean
        }
    }

    fun getConfiguredRepo(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_GITHUB_REPO, DEFAULT_GITHUB_REPO)
        val resolved = resolveMigratedRepo(raw)
        if (raw != null && resolved != raw) {
            prefs.edit().putString(KEY_GITHUB_REPO, resolved).apply()
        }
        return resolved
    }

    fun setConfiguredRepo(context: Context, input: String): String {
        val clean = sanitizeRepoSlug(input) ?: DEFAULT_GITHUB_REPO
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GITHUB_REPO, clean)
            .putLong(KEY_LAST_CHECK_MS, 0L)
            .apply()
        return clean
    }

    fun sanitizeRepoSlug(input: String?): String? {
        if (input.isNullOrBlank()) return null
        var s = input.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .removeSuffix(".git")
            .trim('/')
        val parts = s.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return null
        return "${parts[0]}/${parts[1]}"
    }

    fun hasNetworkConnection(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            false
        }
    }

    fun shouldAutoCheckNow(context: Context): Boolean {
        if (!hasNetworkConnection(context)) return false
        val lastMs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK_MS, 0L)
        return System.currentTimeMillis() - lastMs >= AUTO_CHECK_INTERVAL_MS
    }

    fun markCheckedNow(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
            .apply()
    }

    fun checkLatestRelease(context: Context): CheckResult {
        if (!hasNetworkConnection(context)) {
            return CheckResult.Error("No internet connection")
        }
        val repo = getConfiguredRepo(context)
        val endpoint = "https://api.github.com/repos/$repo/releases/latest"
        return try {
            val conn = openConnectionWithRedirects(endpoint, accept = "application/vnd.github+json")
            try {
                val code = conn.responseCode
                if (code == 404) {
                    markCheckedNow(context)
                    return CheckResult.Error("No published GitHub releases found yet in $repo")
                }
                if (code !in 200..299) {
                    return CheckResult.Error("GitHub returned HTTP $code")
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                markCheckedNow(context)
                parseLatestReleaseJson(body, BuildConfig.VERSION_NAME)
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            CheckResult.Error(t.message ?: "Unable to reach GitHub")
        }
    }

    internal fun parseLatestReleaseJson(jsonText: String, currentVersion: String): CheckResult {
        val obj = JSONObject(jsonText)
        val tagName = obj.optString("tag_name", "").trim()
        if (tagName.isEmpty()) {
            return CheckResult.Error("Release tag is missing")
        }
        val remoteVersion = VersionComparator.normalizeDisplayTag(tagName)
        if (!VersionComparator.isNewer(remoteVersion, currentVersion)) {
            return CheckResult.UpToDate(
                currentVersion = VersionComparator.normalizeDisplayTag(currentVersion),
                latestVersion = remoteVersion,
            )
        }

        val assets = obj.optJSONArray("assets")
        var apkUrl = ""
        var apkName = "NotesAlternative-$remoteVersion.apk"
        var apkSize = 0L
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                if (name.lowercase().endsWith(".apk")) {
                    apkUrl = asset.optString("browser_download_url", "")
                    apkName = name
                    apkSize = asset.optLong("size", 0L)
                    break
                }
            }
        }
        if (apkUrl.isBlank()) {
            return CheckResult.Error("Release $tagName has no APK file attached")
        }

        val release = ReleaseInfo(
            versionName = remoteVersion,
            tagName = tagName,
            title = obj.optString("name", "Notes Alternative v$remoteVersion").ifBlank { "Notes Alternative v$remoteVersion" },
            releaseNotes = obj.optString("body", "").trim(),
            apkDownloadUrl = apkUrl,
            apkFileName = apkName,
            apkSizeBytes = apkSize,
            htmlUrl = obj.optString("html_url", ""),
        )
        return CheckResult.UpdateAvailable(release)
    }

    fun downloadReleaseApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (percent: Int) -> Unit,
    ): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Clean previous update APKs to keep storage lean
        dir.listFiles()?.forEach { it.delete() }

        val safeTag = release.versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val destFile = File(dir, "notes-alternative-$safeTag.apk")
        val tmpFile = File(dir, "notes-alternative-$safeTag.apk.part")

        val conn = openConnectionWithRedirects(release.apkDownloadUrl, accept = "application/octet-stream")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download failed with HTTP $code")
            }
            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastReportedPct = -1
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                        downloaded += n
                        if (totalBytes > 0L) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReportedPct && (pct - lastReportedPct >= 5 || pct == 100)) {
                                lastReportedPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
        } finally {
            conn.disconnect()
        }

        if (!tmpFile.exists() || tmpFile.length() < 1024L) {
            tmpFile.delete()
            throw IllegalStateException("Downloaded APK appears incomplete")
        }
        if (destFile.exists()) destFile.delete()
        check(tmpFile.renameTo(destFile)) { "Failed to finalize downloaded APK" }
        return destFile
    }

    /**
     * Launches Android's system package installer for [apkFile].
     * Returns false if the user must first enable "Allow from this source" in Android Settings.
     */
    fun launchApkInstaller(activity: Activity, apkFile: File): Boolean {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}"),
            )
            activity.startActivity(permIntent)
            return false
        }
        val contentUri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(installIntent)
        return true
    }

    private fun openConnectionWithRedirects(initialUrl: String, accept: String): HttpURLConnection {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "NotesAlternative-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) {
                    throw IllegalStateException("Redirect without Location header")
                }
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects while contacting GitHub")
    }
}
