package com.notesalternative.app.net

import com.notesalternative.app.data.NotebookArchiveCodec
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ephemeral local-network-only HTTP/1.1 server for 100% private QR-code PDF sharing.
 *
 * Security & privacy properties:
 *  - Binds to a random OS-assigned port (ServerSocket(0)) ONLY while the QR sheet is visible.
 *  - Protects the single exported PDF with a cryptographically random 128-bit URL token.
 *  - Returns HTTP 404 for every other path; zero directory listing, zero cloud upload.
 *  - Immediately closes the ServerSocket and background workers upon [close].
 */
class LocalQrPdfServer(
    private val pdfFile: File,
    private val downloadFilename: String,
    private val onDownloadCompleted: (totalDownloads: Int) -> Unit = {},
) : Closeable {

    private val running = AtomicBoolean(false)
    private val downloadCount = AtomicInteger(0)
    private val token: String = generateSecureToken()
    private val safeName: String = sanitizePdfName(downloadFilename)

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null

    val port: Int
        get() = serverSocket?.localPort ?: -1

    val expectedPath: String
        get() {
            val encoded = percentEncodeUtf8(safeName)
            // Keep the QR URL compact & fast to scan even for very long Unicode titles;
            // Content-Disposition always carries the full RFC 5987 UTF-8 filename!
            val pathSegment = if (encoded.length <= 120) encoded else "document.pdf"
            return "/dl/$token/$pathSegment"
        }

    @Throws(Exception::class)
    fun start(overrideHostIp: String? = null): String {
        if (!running.compareAndSet(false, true)) {
            throw IllegalStateException("LocalQrPdfServer is already running")
        }
        val hostIp = overrideHostIp ?: findLocalLanIpAddress()
            ?: run {
                running.set(false)
                throw IllegalStateException("No active Wi-Fi or Hotspot network found")
            }

        val ss = ServerSocket(0).apply {
            reuseAddress = true
        }
        serverSocket = ss
        val pool = Executors.newFixedThreadPool(3)
        workerPool = pool

        acceptThread = Thread({
            while (running.get() && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                } catch (_: SocketException) {
                    // Normal when serverSocket.close() is called
                    break
                } catch (t: Throwable) {
                    if (running.get()) {
                        t.printStackTrace()
                    }
                }
            }
        }, "NotesAlternative-QrPdfServer").apply {
            isDaemon = true
            start()
        }

        return "http://$hostIp:${ss.localPort}$expectedPath"
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            // Drain headers until blank line
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeSimpleResponse(socket.getOutputStream(), 400, "Bad Request")
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val rawPath = parts[1].substringBefore('?')

            if (method != "GET" && method != "HEAD") {
                writeSimpleResponse(socket.getOutputStream(), 405, "Method Not Allowed")
                return
            }
            if (!isAuthorizedPath(rawPath, token)) {
                writeSimpleResponse(socket.getOutputStream(), 404, "Not Found")
                return
            }
            if (!pdfFile.exists() || !pdfFile.isFile) {
                writeSimpleResponse(socket.getOutputStream(), 404, "File Expired")
                return
            }

            val out = socket.getOutputStream()
            val len = pdfFile.length()
            val disposition = buildContentDispositionHeader(safeName)
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: application/pdf\r\n")
                append("Content-Disposition: $disposition\r\n")
                append("Content-Length: $len\r\n")
                append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            out.write(header.toByteArray(StandardCharsets.US_ASCII))

            if (method == "GET") {
                BufferedInputStream(FileInputStream(pdfFile)).use { input ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                }
                out.flush()
                val total = downloadCount.incrementAndGet()
                onDownloadCompleted(total)
            } else {
                out.flush()
            }
        } catch (_: Throwable) {
            // Client disconnected early or socket closed during shutdown
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun writeSimpleResponse(out: OutputStream, code: Int, reason: String) {
        val body = reason.toByteArray(Charsets.UTF_8)
        val resp = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(resp.toByteArray(Charsets.UTF_8))
        out.write(body)
        out.flush()
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) {
            return
        }
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { acceptThread?.interrupt() }
        acceptThread = null
        runCatching { workerPool?.shutdownNow() }
        workerPool = null
    }

    companion object {
        private val secureRandom = SecureRandom()

        fun generateSecureToken(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            val sb = StringBuilder(32)
            for (b in bytes) {
                sb.append(String.format(Locale.US, "%02x", b))
            }
            return sb.toString()
        }

        /**
         * Preserves Unicode/Hebrew letters, English letters, digits, and spaces while removing
         * only illegal filesystem/HTTP characters, always ending in `.pdf`.
         */
        fun sanitizePdfName(raw: String): String {
            val trimmed = raw.trim()
            val withoutExt = if (trimmed.lowercase(Locale.US).endsWith(".pdf")) {
                trimmed.dropLast(4)
            } else {
                trimmed
            }
            val base = NotebookArchiveCodec.sanitizeFileSegment(withoutExt, "Notes Alternative")
            return "$base.pdf"
        }

        /**
         * Builds an RFC 6266 / RFC 5987 compliant `Content-Disposition` value with both an ASCII
         * fallback `filename="..."` and a full UTF-8 `filename*=UTF-8''...` so every modern browser
         * (iOS Safari, Android Chrome, Desktop Chrome/Firefox/Edge) saves Unicode/Hebrew names intact.
         */
        fun buildContentDispositionHeader(pdfFilename: String): String {
            val clean = sanitizePdfName(pdfFilename)
            val baseNoExt = clean.dropLast(4)
            val asciiBase = buildString(baseNoExt.length) {
                for (ch in baseNoExt) {
                    when {
                        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_' || ch == ' ' -> append(ch)
                        else -> append('_')
                    }
                }
            }
                .replace(Regex("_+"), "_")
                .replace(Regex("\\s+"), " ")
                .trim('_', ' ', '.')
                .ifEmpty { "Notes_Alternative" }
            val asciiFallback = "$asciiBase.pdf"
            val utf8Encoded = percentEncodeUtf8(clean)
            return "attachment; filename=\"$asciiFallback\"; filename*=UTF-8''$utf8Encoded"
        }

        fun isAuthorizedPath(requestPath: String, expectedToken: String): Boolean {
            if (expectedToken.isEmpty()) return false
            val prefix = "/dl/$expectedToken/"
            return requestPath.startsWith(prefix) && requestPath.length > prefix.length
        }

        internal fun percentEncodeUtf8(segment: String): String {
            val bytes = segment.toByteArray(StandardCharsets.UTF_8)
            val sb = StringBuilder(bytes.size * 2)
            for (rawByte in bytes) {
                val b = rawByte.toInt() and 0xFF
                val isUnreserved =
                    (b in 'A'.code..'Z'.code) ||
                        (b in 'a'.code..'z'.code) ||
                        (b in '0'.code..'9'.code) ||
                        b == '-'.code ||
                        b == '.'.code ||
                        b == '_'.code ||
                        b == '~'.code
                if (isUnreserved) {
                    sb.append(b.toChar())
                } else {
                    sb.append('%')
                    sb.append(HEX_CHARS[b ushr 4])
                    sb.append(HEX_CHARS[b and 0x0F])
                }
            }
            return sb.toString()
        }

        private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

        /**
         * Finds the best active local IPv4 address (preferring Wi-Fi wlan* / hotspot ap* interfaces).
         */
        fun findLocalLanIpAddress(): String? {
            return try {
                var fallback: String? = null
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                    val name = iface.name.lowercase(Locale.US)
                    val isWifiOrAp = name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan")
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr: InetAddress = addrs.nextElement()
                        if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                        val ip = addr.hostAddress ?: continue
                        if (isWifiOrAp && addr.isSiteLocalAddress) {
                            return ip
                        }
                        if (fallback == null && addr.isSiteLocalAddress) {
                            fallback = ip
                        } else if (fallback == null) {
                            fallback = ip
                        }
                    }
                }
                fallback
            } catch (_: Throwable) {
                null
            }
        }
    }
}
