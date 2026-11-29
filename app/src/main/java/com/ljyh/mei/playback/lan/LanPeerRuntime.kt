package com.ljyh.mei.playback.lan

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** MeloX LAN v1 wire constants. Each TCP message is exactly one UTF-8 JSON line. */
private const val MAGIC = "MELOX_LAN"
private const val VERSION = 1
private const val DISCOVERY_PORT = 47830
private const val DEFAULT_CONTROL_PORT = 47831
private const val MAX_LINE_BYTES = 256 * 1024
private const val MAX_UDP_BYTES = 16 * 1024
private const val MAX_CLIENTS = 8
private const val MAX_PENDING_HANDSHAKES = 8
private const val HANDSHAKE_TIMEOUT_MS = 10_000
private const val MAX_QUEUE_TRACKS = 100
private const val MAX_TRANSFER_BYTES = 64 * 1024
private const val MAX_TEXT_FIELD = 512

/** Playback metadata exchanged using the v1 `state` envelope. Artwork is intentionally not sent. */
data class LanPlaybackState(
    val playing: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int = 100,
    val trackId: String? = null,
    val source: String? = null,
    val index: Int = 0,
    val queueLength: Int = 0,
    val canNext: Boolean = false,
    val canPrevious: Boolean = false,
    val ready: Boolean = false,
    val ended: Boolean = false,
    val serverTimeMs: Long = System.currentTimeMillis(),
) {
    internal fun toJson() = JSONObject()
        .put("playing", playing).put("title", title.take(MAX_TEXT_FIELD))
        .put("artist", artist.take(MAX_TEXT_FIELD)).put("album", album.take(MAX_TEXT_FIELD))
        .put("positionMs", positionMs.coerceAtLeast(0L)).put("durationMs", durationMs.coerceAtLeast(0L))
        .put("volume", volume.coerceIn(0, 100)).put("index", index.coerceAtLeast(0))
        .put("queueLength", queueLength.coerceIn(0, MAX_QUEUE_TRACKS)).put("canNext", canNext)
        .put("canPrevious", canPrevious).put("ready", ready).put("ended", ended)
        .put("serverTimeMs", serverTimeMs)
        .apply { trackId?.takeIf { it.length <= MAX_TEXT_FIELD }?.let { put("trackId", it) }; source?.takeIf { it.length <= MAX_TEXT_FIELD }?.let { put("source", it) } }

    companion object {
        internal fun fromJson(json: JSONObject?): LanPlaybackState {
            val value = json ?: return LanPlaybackState()
            return LanPlaybackState(
                playing = value.optBoolean("playing"), title = value.optString("title").take(MAX_TEXT_FIELD),
                artist = value.optString("artist").take(MAX_TEXT_FIELD), album = value.optString("album").take(MAX_TEXT_FIELD),
                positionMs = value.optLong("positionMs").coerceAtLeast(0), durationMs = value.optLong("durationMs").coerceAtLeast(0),
                volume = value.optInt("volume", 100).coerceIn(0, 100), trackId = value.optString("trackId").takeIf(String::isNotBlank),
                source = value.optString("source").takeIf(String::isNotBlank), index = value.optInt("index").coerceAtLeast(0),
                queueLength = value.optInt("queueLength").coerceIn(0, MAX_QUEUE_TRACKS), canNext = value.optBoolean("canNext"),
                canPrevious = value.optBoolean("canPrevious"), ready = value.optBoolean("ready"), ended = value.optBoolean("ended"),
                serverTimeMs = value.optLong("serverTimeMs", System.currentTimeMillis()),
            )
        }
    }
}

/** Provider identity plus public metadata only; never use this model for URLs, cookies or headers. */
data class LanTrackRef(
    val source: String,
    val id: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
) {
    internal fun toJson() = JSONObject().put("source", source).put("id", id)
        .put("title", title.take(MAX_TEXT_FIELD)).put("artist", artist.take(MAX_TEXT_FIELD))
        .put("album", album.take(MAX_TEXT_FIELD)).put("durationMs", durationMs.coerceAtLeast(0L))

    companion object {
        internal fun fromJson(json: JSONObject?): LanTrackRef? {
            json ?: return null
            val source = json.optString("source")
            val id = json.optString("id")
            if (source.isBlank() || source.length > 64 || id.isBlank() || id.length > MAX_TEXT_FIELD) return null
            return LanTrackRef(source, id, json.optString("title").take(MAX_TEXT_FIELD),
                json.optString("artist").take(MAX_TEXT_FIELD), json.optString("album").take(MAX_TEXT_FIELD),
                json.optLong("durationMs").coerceIn(0L, 24L * 60 * 60 * 1000))
        }
    }
}

/** Host bridge: implement against the app's current player/service on its owning layer. */
interface LanPeerHost {
    fun currentState(): LanPlaybackState
    fun currentTrack(): LanTrackRef?
    fun queueSnapshot(): List<LanTrackRef>
    /** Commands are exactly play, pause, next, previous, or seek (with a non-negative position). */
    fun control(command: String, positionMs: Long? = null): Boolean
    /** Accept only after the upper layer has mapped these NetEase IDs to its own track model. */
    fun acceptNetEaseTransfer(track: LanTrackRef, queue: List<LanTrackRef>, positionMs: Long): Boolean
}

data class LanPeer(
    val deviceId: String,
    val name: String,
    val platform: String,
    val model: String,
    val appVersion: String,
    val address: String,
    val port: Int,
    val pinRequired: Boolean,
    val trusted: Boolean,
    val capabilities: Set<String>,
    val state: LanPlaybackState? = null,
)

enum class LanConnectionStatus { DISCONNECTED, CONNECTING, PIN_REQUIRED, CONNECTED }

data class LanConnection(val status: LanConnectionStatus = LanConnectionStatus.DISCONNECTED, val peer: LanPeer? = null)

/**
 * Small process-scoped v1 peer. Call [start] from the playback/service owner and [close] when it stops.
 * The application must declare INTERNET and, on target API 37, request/grant ACCESS_LOCAL_NETWORK
 * at runtime before calling network operations. This class deliberately does not request permissions.
 * PIN is always required for TCP authentication, even if discovery marks a peer trusted.
 */
class LanPeerRuntime(
    private val deviceId: String = UUID.randomUUID().toString(),
    private val deviceName: String = "Android MeloX",
    private val appVersion: String = "",
    pin: String? = null,
    private val requestedPort: Int = DEFAULT_CONTROL_PORT,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanMutex = Mutex()
    private val connectionMutex = Mutex()
    private val trustedIds = ConcurrentHashMap.newKeySet<String>()
    private val clients = ConcurrentHashMap.newKeySet<ServerPeer>()
    private val pending = AtomicInteger(0)
    private val pinFailures = ConcurrentHashMap<String, AtomicInteger>()
    private val lockedUntil = ConcurrentHashMap<String, Long>()
    private val secureRandom = SecureRandom()
    private val localPin = pin?.takeIf { it.matches(Regex("[0-9]{4,12}")) } ?: newPin()

    private val _peers = MutableStateFlow<List<LanPeer>>(emptyList())
    val peers: StateFlow<List<LanPeer>> = _peers.asStateFlow()
    private val _connection = MutableStateFlow(LanConnection())
    val connection: StateFlow<LanConnection> = _connection.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _remoteState = MutableStateFlow<LanPlaybackState?>(null)
    val remoteState: StateFlow<LanPlaybackState?> = _remoteState.asStateFlow()

    @Volatile private var host: LanPeerHost? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var discovery: DatagramSocket? = null
    @Volatile private var client: OutboundPeer? = null
    @Volatile private var running = false
    @Volatile private var actualPort = requestedPort
    private var acceptJob: Job? = null
    private var discoveryJob: Job? = null
    private var stateJob: Job? = null

    /** Current local pairing PIN. Do not log or transmit it outside the LAN hello exchange. */
    val pairingPin: String get() = localPin
    val controlPort: Int get() = actualPort

    /** Bind TCP at requestedPort..requestedPort+9 and UDP 47830 discovery responder. */
    @Synchronized
    fun start(host: LanPeerHost): Boolean {
        if (running) { this.host = host; return true }
        this.host = host
        var bound: ServerSocket? = null
        for (port in requestedPort.coerceIn(1024, 65526)..(requestedPort.coerceIn(1024, 65526) + 9)) {
            bound = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) } }.getOrNull()
            if (bound != null) break
        }
        if (bound == null) { setError("Could not bind LAN TCP control port") ; return false }
        val listenSocket = bound
        try {
            server = listenSocket
            actualPort = listenSocket.localPort
            val udp = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(DISCOVERY_PORT))
            }
            discovery = udp
            running = true
            acceptJob = scope.launch { acceptLoop(listenSocket) }
            discoveryJob = scope.launch { discoveryLoop(udp) }
            stateJob = scope.launch {
                while (isActive && running) {
                    delay(1_000L)
                    broadcastState()
                }
            }
            return true
        } catch (t: Throwable) {
            runCatching { listenSocket.close() }; server = null
            runCatching { discovery?.close() }; discovery = null
            setError("LAN startup failed: ${t.message ?: t.javaClass.simpleName}")
            return false
        }
    }

    /** Broadcast UDP discovery probes and update [peers]; all sockets are closed on return. */
    suspend fun discover(timeoutMs: Long = 1_500L): List<LanPeer> = scanMutex.withLock {
        withContext(Dispatchers.IO) {
            val found = linkedMapOf<String, LanPeer>()
            val nonce = UUID.randomUUID().toString()
            val request = JSONObject().put("magic", MAGIC).put("v", VERSION).put("type", "discover")
                .put("deviceId", deviceId).put("nonce", nonce)
            DatagramSocket().use { udp ->
                udp.broadcast = true
                val bytes = request.toString().toByteArray(Charsets.UTF_8)
                val targets = linkedSetOf<InetAddress>()
                runCatching { targets += InetAddress.getByName("255.255.255.255") }
                localIpv4()?.let { ip ->
                    val parts = ip.split('.')
                    if (parts.size == 4) runCatching { targets += InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255") }
                }
                targets.forEach { target -> runCatching { udp.send(DatagramPacket(bytes, bytes.size, target, DISCOVERY_PORT)) } }
                val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(100L, 10_000L)
                val buf = ByteArray(MAX_UDP_BYTES)
                while (System.currentTimeMillis() < deadline) {
                    udp.soTimeout = (deadline - System.currentTimeMillis()).coerceIn(1L, 250L).toInt()
                    val packet = DatagramPacket(buf, buf.size)
                    if (runCatching { udp.receive(packet) }.isFailure) continue
                    val msg = parseJson(packet.data, packet.offset, packet.length) ?: continue
                    val foundPeer = parsePeer(msg, packet.address.hostAddress.orEmpty()) ?: continue
                    if (foundPeer.deviceId != deviceId && (msg.optString("nonce").isBlank() || msg.optString("nonce") == nonce)) {
                        found[foundPeer.deviceId] = foundPeer
                    }
                }
            }
            _peers.value = found.values.toList()
            found.values.toList()
        }
    }

    /** Pair to a discovered remote. A valid PIN is required on every fresh connection. */
    suspend fun connect(peer: LanPeer, pin: String): Boolean = connectionMutex.withLock {
        val address = runCatching { InetAddress.getByName(peer.address) }.getOrNull()
        if (address == null || !isLanAddress(address) || peer.port !in 1..65535) {
            setError("Peer address is not a private LAN endpoint")
            return@withLock false
        }
        disconnectInternal()
        _connection.value = LanConnection(LanConnectionStatus.CONNECTING, peer)
        _error.value = null
        withContext(Dispatchers.IO) {
            val socket = try {
                Socket().apply {
                    connect(InetSocketAddress(address, peer.port), 3_000)
                    soTimeout = HANDSHAKE_TIMEOUT_MS
                }
            } catch (t: Throwable) {
                setError("Connection failed: ${t.message ?: t.javaClass.simpleName}")
                _connection.value = LanConnection()
                return@withContext false
            }
            val outbound = try { OutboundPeer(socket) } catch (t: Throwable) {
                runCatching { socket.close() }; setError("Could not open peer streams")
                _connection.value = LanConnection(); return@withContext false
            }
            val result = try { outbound.authenticate(pin) } catch (t: Throwable) {
                outbound.close(); setError("PIN handshake failed: ${t.message ?: t.javaClass.simpleName}")
                _connection.value = LanConnection(); return@withContext false
            }
            if (result == AuthResult.NEED_PIN) {
                outbound.close(); _connection.value = LanConnection(LanConnectionStatus.PIN_REQUIRED, peer)
                return@withContext false
            }
            if (result != AuthResult.OK) {
                outbound.close(); _connection.value = LanConnection(); setError("Peer rejected PIN or protocol")
                return@withContext false
            }
            client = outbound
            trustedIds += peer.deviceId
            socket.soTimeout = 0
            _connection.value = LanConnection(LanConnectionStatus.CONNECTED, peer.copy(trusted = true))
            outbound.readerJob = scope.launch { outbound.readLoop() }
            outbound.request("state", JSONObject())?.optJSONObject("state")?.let { _remoteState.value = LanPlaybackState.fromJson(it) }
            true
        }
    }

    suspend fun disconnect() = connectionMutex.withLock { disconnectInternal() }

    /** Send one allowlisted control action to the paired peer. */
    suspend fun control(command: String, positionMs: Long? = null): Boolean {
        if (command !in setOf("play", "pause", "next", "previous", "seek")) return false
        if (command == "seek" && (positionMs == null || positionMs < 0L)) return false
        val body = JSONObject().put("command", command)
        if (command == "seek") body.put("positionMs", positionMs!!)
        return client?.request("control", body)?.optBoolean("ok") == true
    }

    /** Send a bounded NetEase-only current track + queue snapshot; other providers are rejected. */
    suspend fun transferCurrentQueue(positionMs: Long? = null): Boolean {
        val source = host ?: return false
        val track = source.currentTrack() ?: return false
        val queue = source.queueSnapshot()
        val state = source.currentState()
        if (!validNetEaseTrack(track) || queue.isEmpty() || queue.size > MAX_QUEUE_TRACKS || queue.any { !validNetEaseTrack(it) }) {
            setError("Transfer supports only a queue of at most $MAX_QUEUE_TRACKS numeric NetEase track IDs")
            return false
        }
        val pos = (positionMs ?: state.positionMs).coerceAtLeast(0L)
        val body = JSONObject().put("track", track.toJson())
            .put("queue", JSONArray().apply { queue.forEach { put(it.toJson()) } })
            .put("positionMs", pos)
        if (body.toString().toByteArray(Charsets.UTF_8).size > MAX_TRANSFER_BYTES) {
            setError("Queue transfer exceeds the size limit")
            return false
        }
        return client?.request("transfer", body)?.optBoolean("ok") == true
    }

    override fun close() {
        synchronized(this) {
            if (!running && server == null && client == null) { scope.cancel(); return }
            running = false
            acceptJob?.cancel(); discoveryJob?.cancel(); stateJob?.cancel()
            acceptJob = null; discoveryJob = null; stateJob = null
            runCatching { server?.close() }; server = null
            runCatching { discovery?.close() }; discovery = null
            clients.toList().forEach { it.close() }; clients.clear()
        }
        runCatching { client?.close() }; client = null
        _connection.value = LanConnection(); _remoteState.value = null
        scope.cancel()
    }

    private fun disconnectInternal() {
        client?.close(); client = null
        _remoteState.value = null
        _connection.value = LanConnection()
    }

    private suspend fun acceptLoop(listen: ServerSocket) {
        while (running) {
            val socket = try { listen.accept() } catch (_: SocketException) { break } catch (_: Throwable) { if (!running) break else continue }
            val pendingCount = pending.incrementAndGet()
            if (clients.size + pendingCount > MAX_CLIENTS || pendingCount > MAX_PENDING_HANDSHAKES) {
                pending.decrementAndGet(); runCatching { socket.close() }; continue
            }
            scope.launch {
                try {
                    val peer = ServerPeer(socket)
                    if (!peer.authenticate()) { peer.close(); return@launch }
                    if (!running || clients.size >= MAX_CLIENTS) { peer.close(); return@launch }
                    clients += peer
                    peer.readerJob = scope.launch { peer.readLoop() }
                    peer.send(JSONObject().put("type", "event").put("event", "state").put("state", safeSnapshot().toJson()))
                } catch (t: Throwable) {
                    runCatching { socket.close() }
                } finally { pending.decrementAndGet() }
            }
        }
    }

    private suspend fun discoveryLoop(udp: DatagramSocket) {
        val buffer = ByteArray(MAX_UDP_BYTES)
        while (running && !udp.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try { udp.receive(packet) } catch (_: SocketException) { break } catch (_: Throwable) { if (!running) break else continue }
            val request = parseJson(packet.data, packet.offset, packet.length) ?: continue
            if (request.optString("magic") != MAGIC || request.optInt("v") != VERSION || request.optString("type") !in setOf("discover", "announce")) continue
            val requester = request.optString("deviceId")
            val trusted = requester.isNotBlank() && requester in trustedIds
            val announcement = JSONObject().put("magic", MAGIC).put("v", VERSION).put("type", "announce")
                .put("deviceId", deviceId).put("name", deviceName.take(MAX_TEXT_FIELD)).put("platform", "android")
                .put("model", System.getProperty("os.arch") ?: "Android").put("appVersion", appVersion.take(64))
                .put("port", actualPort).put("pinRequired", true).put("trusted", trusted)
                .put("capabilities", JSONArray(listOf("control", "transfer")))
                .put("address", localIpv4().orEmpty()).put("nonce", request.optString("nonce"))
            val bytes = announcement.toString().toByteArray(Charsets.UTF_8)
            if (bytes.size <= MAX_UDP_BYTES) runCatching {
                udp.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
            }
        }
    }

    private suspend fun broadcastState() {
        if (!running || clients.isEmpty()) return
        val json = JSONObject().put("type", "event").put("event", "state").put("state", safeSnapshot().toJson())
        clients.toList().forEach { it.send(json) }
    }

    private fun safeSnapshot(): LanPlaybackState = runCatching { host?.currentState() ?: LanPlaybackState() }.getOrDefault(LanPlaybackState())

    private inner class ServerPeer(private val socket: Socket) {
        private val closed = AtomicBoolean(false)
        private val input = BufferedInputStream(socket.getInputStream())
        private val output = BufferedOutputStream(socket.getOutputStream())
        @Volatile private var authenticated = false
        @Volatile var readerJob: Job? = null
        private var peerId = ""

        suspend fun authenticate(): Boolean = withContext(Dispatchers.IO) {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val address = socket.inetAddress.hostAddress.orEmpty()
            if ((lockedUntil[address] ?: 0L) > System.currentTimeMillis()) {
                send(JSONObject().put("type", "auth_failed").put("reason", "locked")); return@withContext false
            }
            var msg = withTimeout(HANDSHAKE_TIMEOUT_MS.toLong()) { readJson() } ?: return@withContext false
            if (msg.optString("type") != "hello" || msg.optInt("v", VERSION) != VERSION) return@withContext false
            peerId = msg.optString("deviceId").take(128)
            if (peerId.isBlank() || peerId == deviceId) return@withContext false
            var peerName = msg.optString("deviceName").take(MAX_TEXT_FIELD).ifBlank { "MeloX" }
            var platform = msg.optString("platform").take(64)
            var attempts = 0
            var ok = false
            while (attempts < 5) {
                if (msg.optString("pin") == localPin) { ok = true; break }
                send(JSONObject().put("type", "auth_required").put("pinRequired", true).put("attemptsLeft", 4 - attempts))
                attempts++
                msg = withTimeout(HANDSHAKE_TIMEOUT_MS.toLong()) { readJson() } ?: return@withContext false
                if (msg.optString("type") != "hello" || msg.optInt("v", VERSION) != VERSION || msg.optString("deviceId") != peerId) return@withContext false
                peerName = msg.optString("deviceName").take(MAX_TEXT_FIELD).ifBlank { peerName }
                platform = msg.optString("platform").take(64).ifBlank { platform }
            }
            if (!ok) {
                val failures = pinFailures.computeIfAbsent(address) { AtomicInteger() }.incrementAndGet()
                if (failures >= 10) { lockedUntil[address] = System.currentTimeMillis() + 60_000L; pinFailures.remove(address) }
                send(JSONObject().put("type", "auth_failed").put("reason", "pin")); return@withContext false
            }
            trustedIds += peerId
            authenticated = true
            send(JSONObject().put("type", "auth_ok").put("trusted", true).put("deviceId", deviceId)
                .put("deviceName", deviceName.take(MAX_TEXT_FIELD)).put("platform", "android")
                .put("capabilities", JSONArray(listOf("control", "transfer"))).put("port", actualPort))
            socket.soTimeout = 0
            true
        }

        suspend fun readLoop() {
            try {
                while (running && authenticated && !closed.get()) {
                    val request = readJson() ?: break
                    if (request.optString("type") != "request") continue
                    handleRequest(request)
                }
            } catch (_: Throwable) { } finally { close() }
        }

        private suspend fun handleRequest(request: JSONObject) {
            val id = request.optString("id").take(128)
            val action = request.optString("action")
            val response = JSONObject().put("type", "response").put("id", id)
            when (action) {
                "state" -> response.put("ok", true).put("state", safeSnapshot().toJson())
                "control" -> {
                    val command = request.optString("command")
                    val position = request.optLong("positionMs", -1L).takeIf { it >= 0 }
                    val valid = command in setOf("play", "pause", "next", "previous") || (command == "seek" && position != null)
                    val accepted = valid && runCatching { host?.control(command, position) == true }.getOrDefault(false)
                    response.put("ok", accepted)
                    if (!accepted) response.put("error", if (valid) "control_rejected" else "invalid_command")
                }
                "transfer" -> {
                    if (!authenticated || request.toString().toByteArray(Charsets.UTF_8).size > MAX_TRANSFER_BYTES) {
                        response.put("ok", false).put("error", "transfer_too_large")
                    } else {
                        val track = LanTrackRef.fromJson(request.optJSONObject("track"))
                        val queueArray = request.optJSONArray("queue")
                        val queue = parseQueue(queueArray)
                        val position = request.optLong("positionMs", 0L)
                        val supported = track != null && validNetEaseTrack(track) && queue != null && queue.isNotEmpty() && queue.size <= MAX_QUEUE_TRACKS && queue.all(::validNetEaseTrack) && position >= 0L
                        if (!supported) response.put("ok", false).put("error", "unsupported_track_or_invalid_queue")
                        else {
                            val accepted = runCatching { host?.acceptNetEaseTransfer(track!!, queue!!, position) == true }.getOrDefault(false)
                            response.put("ok", accepted)
                            if (!accepted) response.put("error", "transfer_rejected")
                        }
                    }
                }
                else -> response.put("ok", false).put("error", "unknown_action")
            }
            send(response)
        }

        private fun readJson(): JSONObject? = readBoundedJson(input)

        fun send(json: JSONObject): Boolean = sendLine(output, json)
        fun close() {
            if (!closed.compareAndSet(false, true)) return
            authenticated = false
            readerJob?.cancel(); clients.remove(this)
            runCatching { socket.close() }
        }
    }

    private inner class OutboundPeer(private val socket: Socket) {
        private val input = BufferedInputStream(socket.getInputStream())
        private val output = BufferedOutputStream(socket.getOutputStream())
        private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
        @Volatile var readerJob: Job? = null
        private val writeLock = Any()
        private val closed = AtomicBoolean(false)

        fun authenticate(pin: String): AuthResult {
            if (!pin.matches(Regex("[0-9]{4,12}"))) return AuthResult.NEED_PIN
            var hello = hello(pin)
            repeat(5) {
                if (!send(hello)) return AuthResult.FAILED
                val reply = readJson() ?: return AuthResult.FAILED
                when (reply.optString("type")) {
                    "auth_ok" -> return AuthResult.OK
                    "auth_required" -> { hello = hello(pin) }
                    "auth_failed" -> return AuthResult.FAILED
                    else -> return AuthResult.FAILED
                }
            }
            return AuthResult.FAILED
        }

        private fun hello(pin: String) = JSONObject().put("type", "hello").put("v", VERSION)
            .put("deviceId", deviceId).put("deviceName", deviceName.take(MAX_TEXT_FIELD))
            .put("platform", "android").put("appVersion", appVersion.take(64)).put("pin", pin)

        suspend fun request(action: String, payload: JSONObject): JSONObject? {
            if (closed.get()) return null
            val id = UUID.randomUUID().toString()
            val req = JSONObject().put("id", id).put("type", "request").put("action", action)
            payload.keys().forEach { key -> req.put(key, payload.opt(key)) }
            if (req.toString().toByteArray(Charsets.UTF_8).size > MAX_LINE_BYTES) return null
            val waiter = CompletableDeferred<JSONObject>()
            pendingRequests[id] = waiter
            try {
                if (!send(req)) return null
                return withTimeout(5_000L) { waiter.await() }
            } catch (e: CancellationException) { throw e } catch (_: Throwable) { return null }
            finally { pendingRequests.remove(id) }
        }

        suspend fun readLoop() {
            try {
                while (!closed.get()) {
                    val msg = readJson() ?: break
                    when (msg.optString("type")) {
                        "response" -> pendingRequests.remove(msg.optString("id"))?.complete(msg)
                        "event" -> if (msg.optString("event") == "state") _remoteState.value = LanPlaybackState.fromJson(msg.optJSONObject("state"))
                    }
                }
            } catch (_: Throwable) { } finally {
                close()
                if (client === this) {
                    client = null
                    _connection.value = LanConnection()
                    _remoteState.value = null
                }
            }
        }

        private fun send(value: JSONObject): Boolean = synchronized(writeLock) { sendLine(output, value) }
        private fun readJson(): JSONObject? = readBoundedJson(input)
        fun close() {
            if (!closed.compareAndSet(false, true)) return
            readerJob?.cancel()
            pendingRequests.values.forEach { it.cancel() }; pendingRequests.clear()
            runCatching { socket.close() }
        }
    }

    private enum class AuthResult { OK, NEED_PIN, FAILED }

    private fun sendLine(output: BufferedOutputStream, value: JSONObject): Boolean {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_LINE_BYTES) return false
        return synchronized(output) {
            runCatching { output.write(bytes); output.write('\n'.code); output.flush(); true }.getOrDefault(false)
        }
    }

    private fun readBoundedJson(input: BufferedInputStream): JSONObject? {
        val bytes = java.io.ByteArrayOutputStream()
        while (bytes.size() <= MAX_LINE_BYTES) {
            val b = input.read()
            if (b < 0) return if (bytes.size() == 0) null else null
            if (b == '\n'.code) {
                val data = bytes.toByteArray()
                val length = if (data.lastOrNull() == '\r'.code.toByte()) data.size - 1 else data.size
                if (length > MAX_LINE_BYTES) return null
                return parseJson(data, 0, length)
            }
            bytes.write(b)
        }
        return null
    }

    private fun parseJson(bytes: ByteArray, offset: Int, length: Int): JSONObject? {
        if (length <= 0 || length > MAX_LINE_BYTES) return null
        return runCatching { JSONObject(String(bytes, offset, length, Charsets.UTF_8)) }.getOrNull()
    }

    private fun parsePeer(msg: JSONObject, senderAddress: String): LanPeer? {
        if (msg.optString("magic") != MAGIC || msg.optInt("v") != VERSION || msg.optString("type") != "announce") return null
        val id = msg.optString("deviceId").takeIf(String::isNotBlank) ?: return null
        val port = msg.optInt("port", DEFAULT_CONTROL_PORT).takeIf { it in 1..65535 } ?: return null
        val caps = msg.optJSONArray("capabilities")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet() }.orEmpty()
        return LanPeer(id, msg.optString("name").ifBlank { "MeloX" }.take(MAX_TEXT_FIELD), msg.optString("platform").take(64),
            msg.optString("model").take(MAX_TEXT_FIELD), msg.optString("appVersion").take(64),
            senderAddress, port, msg.optBoolean("pinRequired", true), msg.optBoolean("trusted"),
            caps, if (msg.optBoolean("trusted")) LanPlaybackState.fromJson(msg.optJSONObject("state")) else null)
    }

    private fun parseQueue(array: JSONArray?): List<LanTrackRef>? {
        array ?: return null
        if (array.length() !in 1..MAX_QUEUE_TRACKS) return null
        val result = ArrayList<LanTrackRef>(array.length())
        for (i in 0 until array.length()) result += LanTrackRef.fromJson(array.optJSONObject(i)) ?: return null
        return result
    }

    private fun validNetEaseTrack(track: LanTrackRef): Boolean =
        track.source == "netease" && track.id.matches(Regex("[0-9]{1,20}")) && track.id.toLongOrNull()?.let { it > 0L } == true

    private fun localIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList().asSequence() }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private fun isLanAddress(address: InetAddress): Boolean =
        address.isSiteLocalAddress || address.isLinkLocalAddress

    private fun setError(message: String) { _error.value = message.take(300) }
    private fun newPin(): String = (secureRandom.nextInt(9_000) + 1_000).toString()
}
