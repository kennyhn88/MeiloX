package com.ljyh.mei.playback.dlna

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking

/** A short-lived HTTP endpoint exposed only to the selected renderer. */
internal class DlnaMediaProxy(
    private val context: Context,
    private val rendererAddress: InetAddress,
    private val sourceProvider: suspend () -> DlnaMediaSource?,
) : AutoCloseable {
    private val token = randomToken()
    private val path = "/dlna/$token"
    private val server = ServerSocket()
    private val closed = AtomicBoolean(false)
    private val requestCount = AtomicInteger(0)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val upstreamConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    private val workers = ThreadPoolExecutor(
        MAX_CLIENTS, MAX_CLIENTS, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_QUEUED_CLIENTS),
    )
    @Volatile private var acceptThread: Thread? = null

    init {
        require(DlnaNetwork.isLanAddress(rendererAddress)) { "Renderer must be on a private LAN address" }
    }

    fun start(): String {
        check(!closed.get())
        val localAddress = java.net.DatagramSocket().use { route ->
            route.connect(rendererAddress, 1900)
            route.localAddress
        }
        require(DlnaNetwork.isLanAddress(localAddress)) { "No usable local LAN interface" }
        server.reuseAddress = false
        server.bind(java.net.InetSocketAddress(localAddress, 0), MAX_CLIENTS)
        acceptThread = Thread(::acceptLoop, "MeiloX-DLNA-proxy-accept").apply {
            isDaemon = true
            start()
        }
        return "http://${formatHost(localAddress)}:${server.localPort}$path"
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val client = try { server.accept() } catch (_: Exception) { break }
            if (client.inetAddress != rendererAddress || activeSockets.size >= MAX_CLIENTS || workers.queue.size >= MAX_QUEUED_CLIENTS) {
                runCatching { client.close() }
                continue
            }
            activeSockets.add(client)
            try {
                workers.execute {
                    try { client.use { serve(it) } }
                    catch (_: Exception) { /* A client disconnect or upstream failure is isolated to this request. */ }
                    finally { activeSockets.remove(client) }
                }
            } catch (_: Exception) {
                activeSockets.remove(client)
                runCatching { client.close() }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 12_000
        val input = BufferedInputStream(socket.getInputStream())
        val requestLine = readLine(input, MAX_LINE_BYTES) ?: return
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0)
        val requestTarget = parts.getOrNull(1)
        val version = parts.getOrNull(2)
        if (version !in setOf("HTTP/1.0", "HTTP/1.1") || method !in setOf("GET", "HEAD")) {
            sendError(socket, 405)
            return
        }
        // No query string, alternate paths, encoded separators, or token prefixes are accepted.
        if (requestTarget != path) {
            sendError(socket, 404)
            return
        }
        val requestHeaders = linkedMapOf<String, String>()
        var headerBytes = 0
        while (true) {
            val line = readLine(input, MAX_HEADER_BYTES) ?: run { sendError(socket, 400); return }
            headerBytes += line.length + 2
            if (headerBytes > MAX_HEADER_BYTES) { sendError(socket, 431); return }
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) { sendError(socket, 400); return }
            val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            val value = line.substring(colon + 1).trim()
            if (!name.matches(Regex("[a-z0-9!#$%&'*+.^_`|~-]{1,128}")) || value.any { it == '\r' || it == '\n' }) {
                sendError(socket, 400)
                return
            }
            if (name !in requestHeaders && value.length <= MAX_HEADER_BYTES) requestHeaders[name] = value
        }
        val requestLength = requestHeaders["content-length"]?.toLongOrNull()
        if (requestHeaders["transfer-encoding"] != null || (requestHeaders.containsKey("content-length") && requestLength == null) ||
            requestLength != null && requestLength != 0L) {
            sendError(socket, 400)
            return
        }
        if (requestCount.incrementAndGet() > MAX_REQUESTS) { sendError(socket, 429); return }

        // A refreshed source is required for every request; opaque URL tokens never encode the source URI.
        val source = runCatching { runBlocking { sourceProvider() } }.getOrNull()
        if (source == null) { sendError(socket, 503); return }
        if (runCatching { validateSource(source) }.isFailure) {
            sendError(socket, 502)
            return
        }
        when (URIKind.of(source.uri)) {
            URIKind.HTTP -> proxyHttp(socket, method == "HEAD", requestHeaders, source)
            URIKind.FILE, URIKind.CONTENT -> proxyLocal(socket, method == "HEAD", requestHeaders, source)
            null -> sendError(socket, 415)
        }
    }

    private fun validateSource(source: DlnaMediaSource) {
        require(source.uri.length <= 16_384 && source.mimeType.length <= 256)
        val uri = Uri.parse(source.uri)
        require(uri.scheme in setOf("http", "https", "file", "content")) { "Unsupported media source scheme" }
        if (uri.scheme == "http" || uri.scheme == "https") {
            val parsed = java.net.URI(source.uri)
            require(parsed.host != null && parsed.rawUserInfo == null && parsed.fragment == null) { "Invalid media source URL" }
        }
        source.headers.forEach { (name, value) ->
            require(name.matches(Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,128}"))) { "Invalid upstream header name" }
            require(value.length <= 8_192 && value.none { it == '\r' || it == '\n' }) { "Invalid upstream header value" }
            require(name.lowercase(Locale.ROOT) !in FORBIDDEN_SOURCE_HEADERS) { "Unsafe upstream header" }
        }
    }

    private fun proxyHttp(socket: Socket, head: Boolean, incoming: Map<String, String>, source: DlnaMediaSource) {
        val url = URL(source.uri)
        val connection = (url.openConnection() as? HttpURLConnection) ?: error("Unsupported media connection")
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10_000
        connection.readTimeout = 30_000
        connection.requestMethod = if (head) "HEAD" else "GET"
        connection.setRequestProperty("Accept-Encoding", "identity")
        source.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        FORWARDED_REQUEST_HEADERS.forEach { name -> incoming[name]?.let { connection.setRequestProperty(name, it) } }
        upstreamConnections.add(connection)
        try {
            val status = connection.responseCode
            val body = if (head || status in 100..199 || status == 204 || status == 304) null
                else (runCatching { connection.inputStream }.getOrNull() ?: connection.errorStream)
            val forwarded = linkedMapOf<String, String>()
            listOf("Content-Length", "Content-Range", "Accept-Ranges", "Last-Modified", "ETag", "Cache-Control").forEach { key ->
                connection.getHeaderField(key)?.takeIf(::safeHeaderValue)?.let { forwarded[key] = it }
            }
            val responseMime = connection.contentType?.substringBefore(';')?.takeIf(::safeMime) ?: source.mimeType
            writeResponse(socket, status, responseMime, forwarded)
            if (!head && body != null && status !in 100..199 && status != 204 && status != 304) stream(body, socket)
        } finally {
            upstreamConnections.remove(connection)
            connection.disconnect()
        }
    }

    private fun proxyLocal(socket: Socket, head: Boolean, incoming: Map<String, String>, source: DlnaMediaSource) {
        val uri = Uri.parse(source.uri)
        val file = if (uri.scheme == "file") File(uri.path ?: "") else null
        val total = if (file != null) file.length().takeIf { file.isFile && it >= 0L } ?: -1L else runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor -> descriptor.length }
        }.getOrNull() ?: -1L
        if (total < 0L) { sendError(socket, 502); return }
        val requested = incoming["range"]
        val range = parseRange(requested, total)
        if (requested != null && range == null) {
            writeResponse(socket, 416, source.mimeType, mapOf("Content-Range" to "bytes */$total", "Content-Length" to "0", "Accept-Ranges" to "bytes"))
            return
        }
        val start = range?.first ?: 0L
        val end = range?.last ?: (total - 1L)
        val count = if (total == 0L) 0L else end - start + 1
        val headers = linkedMapOf("Content-Length" to count.toString(), "Accept-Ranges" to "bytes")
        if (range != null) headers["Content-Range"] = "bytes $start-$end/$total"
        writeResponse(socket, if (range == null) 200 else 206, source.mimeType, headers)
        if (head || count == 0L) return
        val stream = if (file != null) file.inputStream() else context.contentResolver.openInputStream(uri)
            ?: error("Unable to open local media")
        stream.use { input ->
            skipExactly(input, start)
            copyLimited(input, socket.getOutputStream(), count)
        }
    }

    private fun stream(input: InputStream, socket: Socket) {
        input.use { source -> copyLimited(source, socket.getOutputStream(), MAX_RESPONSE_BYTES) }
    }

    private fun copyLimited(input: InputStream, output: java.io.OutputStream, limit: Long) {
        var sent = 0L
        val buffer = ByteArray(32 * 1024)
        while (!closed.get()) {
            if (sent >= limit) return
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - sent).toInt())
            if (read < 0) return
            if (read == 0) continue
            sent += read
            output.write(buffer, 0, read)
            if (sent >= limit) return
        }
    }

    private fun skipExactly(input: InputStream, amount: Long) {
        var remaining = amount
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) remaining -= skipped
            else if (input.read() < 0) error("Media source ended before requested range") else remaining--
        }
    }

    private fun sendError(socket: Socket, code: Int) = writeResponse(
        socket, code, "text/plain", mapOf("Content-Length" to "0", "Cache-Control" to "no-store"),
    )

    private fun writeResponse(socket: Socket, code: Int, mime: String, extra: Map<String, String>) {
        val reason = when (code) {
            200 -> "OK"; 206 -> "Partial Content"; 400 -> "Bad Request"; 404 -> "Not Found"
            405 -> "Method Not Allowed"; 415 -> "Unsupported Media Type"; 416 -> "Range Not Satisfiable"
            429 -> "Too Many Requests"; 431 -> "Request Header Fields Too Large"; 502 -> "Bad Gateway"
            503 -> "Service Unavailable"; else -> "Upstream Response"
        }
        val safeMime = mime.takeIf(::safeMime) ?: "application/octet-stream"
        val response = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(safeMime).append("\r\nConnection: close\r\n")
            append("transferMode.dlna.org: Streaming\r\n")
            append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n")
            extra.forEach { (name, value) -> if (safeHeaderValue(value)) append(name).append(": ").append(value).append("\r\n") }
            append("\r\n")
        }
        socket.getOutputStream().apply { write(response.toByteArray(Charsets.US_ASCII)); flush() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        acceptThread?.interrupt()
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        upstreamConnections.forEach { runCatching { it.disconnect() } }
        upstreamConnections.clear()
        workers.shutdownNow()
    }

    private enum class URIKind { HTTP, FILE, CONTENT;
        companion object {
            fun of(value: String): URIKind? = when (Uri.parse(value).scheme?.lowercase(Locale.ROOT)) {
                "http", "https" -> HTTP
                "file" -> FILE
                "content" -> CONTENT
                else -> null
            }
        }
    }

    companion object {
        private const val MAX_CLIENTS = 4
        private const val MAX_QUEUED_CLIENTS = 4
        private const val MAX_REQUESTS = 256
        private const val MAX_LINE_BYTES = 8 * 1024
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024 * 1024
        private val FORWARDED_REQUEST_HEADERS = listOf("range", "if-range", "if-none-match", "if-modified-since", "accept", "accept-language")
        private val FORBIDDEN_SOURCE_HEADERS = setOf(
            "host", "connection", "content-length", "transfer-encoding", "proxy-authorization", "proxy-connection",
        )
        private val random = SecureRandom()

        private fun randomToken(): String = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        private fun formatHost(address: InetAddress): String = if (address.address.size == 16) "[${address.hostAddress.substringBefore('%')}]" else address.hostAddress

        private fun safeHeaderValue(value: String): Boolean = value.length <= 8_192 && value.none { it == '\r' || it == '\n' || it.code < 0x20 && it != '\t' }

        private fun safeMime(value: String): Boolean = value.length <= 256 && value.matches(Regex("[A-Za-z0-9!#$&^_.+/-]+"))

        private fun readLine(input: InputStream, maxBytes: Int): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0) return if (bytes.size() == 0) null else error("Truncated HTTP line")
                if (next == '\n'.code) break
                require(bytes.size() < maxBytes) { "HTTP request line/header too long" }
                if (next != '\r'.code) bytes.write(next)
            }
            return bytes.toString("US-ASCII")
        }

        private fun parseRange(value: String?, total: Long): LongRange? {
            if (value == null || total <= 0 || !value.startsWith("bytes=", true) || value.contains(',')) return null
            val parts = value.substringAfter('=').split('-', limit = 2)
            if (parts.size != 2) return null
            if (parts[0].isBlank()) {
                val suffix = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
                return (total - suffix).coerceAtLeast(0L)..(total - 1L)
            }
            val start = parts[0].toLongOrNull()?.takeIf { it in 0 until total } ?: return null
            val end = parts[1].takeIf { it.isNotBlank() }?.toLongOrNull() ?: (total - 1L)
            if (end < start) return null
            return start..minOf(end, total - 1L)
        }
    }
}
