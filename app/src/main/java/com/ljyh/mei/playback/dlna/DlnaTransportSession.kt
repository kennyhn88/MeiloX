package com.ljyh.mei.playback.dlna

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Standalone UPnP AVTransport session. Owns discovery/control/proxy resources but not the host
 * playback queue. Construct from a service or ViewModel and collect [state] from Compose.
 */
class DlnaTransportSession(
    context: Context,
    private val host: DlnaPlaybackHost,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commandMutex = Mutex()
    private val mutableState = MutableStateFlow(DlnaSessionState())
    val state: StateFlow<DlnaSessionState> = mutableState.asStateFlow()

    @Volatile private var proxy: DlnaMediaProxy? = null
    @Volatile private var polling: Job? = null
    @Volatile private var activeMediaId: String? = null
    @Volatile private var disposed = false
    private var lastSampleAt = 0L
    private var lastPositionMs = 0L
    private var endNotifiedFor: String? = null

    /** Performs a bounded SSDP scan; concurrent scans are serialized by [DlnaDiscovery]. */
    suspend fun discover(durationMs: Long = 3_000L, maxDevices: Int = 32): List<DlnaRenderer> {
        ensureOpen()
        mutableState.value = mutableState.value.copy(busy = true, error = null)
        return try {
            DlnaDiscovery.scan(appContext, durationMs, maxDevices)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            mutableState.value = mutableState.value.copy(error = failure.message ?: "DLNA discovery failed")
            emptyList()
        } finally {
            mutableState.value = mutableState.value.copy(busy = false)
        }
    }

    /** Connects and begins playback on [renderer]. All renderer media URLs are proxy URLs. */
    suspend fun connect(renderer: DlnaRenderer): Boolean {
        ensureOpen()
        return commandMutex.withLock {
            mutableState.value = mutableState.value.copy(busy = true, error = null)
            var candidateProxy: DlnaMediaProxy? = null
            try {
                closeCurrentLocked(stopRenderer = true)
                val source = host.currentSource() ?: error("No current media source is available")
                require(source.uri.isNotBlank()) { "Current media source URI is empty" }
                require(source.durationMs >= 0L && source.positionMs >= 0L) { "Invalid media timing" }
                val endpoint = renderer.avTransport
                // Revalidate all cached SSDP/description URLs at use time, including DNS results.
                DlnaNetwork.validateRendererUrl(endpoint.controlUrl)
                DlnaNetwork.validateRendererUrl(renderer.location)
                require(DlnaNetwork.isLanAddress(renderer.address)) { "Renderer is not on a private LAN" }

                candidateProxy = DlnaMediaProxy(appContext, renderer.address) {
                    val fresh = host.currentSource() ?: error("Host has no refreshed source")
                    val expected = source.mediaId
                    if (expected.isNotBlank() && fresh.mediaId != expected) {
                        error("Current media changed while the DLNA session is active")
                    }
                    fresh
                }
                val proxyUrl = candidateProxy.start()
                withContext(Dispatchers.IO) {
                    runCatching { DlnaController.call(endpoint, "Stop") }
                    DlnaController.call(endpoint, "SetAVTransportURI", mapOf(
                        "CurrentURI" to proxyUrl,
                        "CurrentURIMetaData" to DlnaController.metadata(source, proxyUrl),
                    ))
                    DlnaController.call(endpoint, "Play", mapOf("Speed" to "1"))
                }
                var confirmed = false
                repeat(6) {
                    if (!confirmed) {
                        delay(300)
                        val info = withContext(Dispatchers.IO) { DlnaController.call(endpoint, "GetTransportInfo") }
                        confirmed = info["CurrentTransportState"] == "PLAYING"
                    }
                }
                check(confirmed) { "Renderer did not confirm playback; it may not support this audio format" }
                if (source.positionMs > 1_000L) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            DlnaController.call(endpoint, "Seek", mapOf("Unit" to "REL_TIME", "Target" to DlnaController.time(source.positionMs)))
                        }
                    }
                }
                host.onRemotePlaybackStarted(source)
                proxy = candidateProxy
                candidateProxy = null
                activeMediaId = source.mediaId
                endNotifiedFor = null
                lastPositionMs = source.positionMs
                lastSampleAt = SystemClock.elapsedRealtime()
                mutableState.value = DlnaSessionState(
                    renderer = renderer,
                    busy = false,
                    transportState = "PLAYING",
                    playing = true,
                    positionMs = source.positionMs,
                    durationMs = source.durationMs,
                )
                polling?.cancel()
                polling = scope.launch { poll(renderer) }
                true
            } catch (cancelled: CancellationException) {
                candidateProxy?.close()
                runCatching { withContext(Dispatchers.IO) { DlnaController.call(renderer.avTransport, "Stop") } }
                throw cancelled
            } catch (failure: Exception) {
                candidateProxy?.close()
                runCatching { withContext(Dispatchers.IO) { DlnaController.call(renderer.avTransport, "Stop") } }
                mutableState.value = mutableState.value.copy(
                    busy = false,
                    error = failure.message ?: "DLNA playback failed",
                )
                false
            } finally {
                mutableState.value = mutableState.value.copy(busy = false)
            }
        }
    }

    suspend fun play() = command { renderer ->
        DlnaController.call(renderer.avTransport, "Play", mapOf("Speed" to "1"))
        updatePlayback(playing = true)
    }

    suspend fun pause() = command { renderer ->
        DlnaController.call(renderer.avTransport, "Pause")
        updatePlayback(playing = false)
    }

    suspend fun togglePlayback() {
        if (mutableState.value.playing) pause() else play()
    }

    suspend fun seek(positionMs: Long) = command { renderer ->
        val duration = mutableState.value.durationMs
        val target = positionMs.coerceAtLeast(0L).let { if (duration > 0L) it.coerceAtMost(duration) else it }
        DlnaController.call(renderer.avTransport, "Seek", mapOf("Unit" to "REL_TIME", "Target" to DlnaController.time(target)))
        lastPositionMs = target
        lastSampleAt = SystemClock.elapsedRealtime()
        mutableState.value = mutableState.value.copy(positionMs = target)
    }

    suspend fun setVolume(volume: Float) = command { renderer ->
        val service = renderer.renderingControl ?: error("Renderer does not expose RenderingControl")
        val value = (volume.coerceIn(0f, 1f) * 100f).toInt()
        DlnaController.call(service, "SetVolume", mapOf("Channel" to "Master", "DesiredVolume" to value.toString()))
        mutableState.value = mutableState.value.copy(volume = value / 100f)
    }

    /** Stops renderer playback and ends the session, optionally restoring local playback. */
    suspend fun stop(resumeLocal: Boolean = false) = disconnect(resumeLocal)

    suspend fun disconnect(resumeLocal: Boolean = true) {
        if (disposed) return
        polling?.cancel()
        polling = null
        var position = displayedPositionMs()
        var wasPlaying = mutableState.value.playing
        var hadSession = false
        commandMutex.withLock {
            val oldRenderer = mutableState.value.renderer
            hadSession = oldRenderer != null
            position = displayedPositionMs()
            wasPlaying = mutableState.value.playing
            closeCurrentLocked(stopRenderer = true)
        }
        if (hadSession) runCatching { host.onRemotePlaybackEnded(resumeLocal, position, wasPlaying) }
    }

    /** Position estimate advances between polling samples while the renderer reports PLAYING. */
    fun displayedPositionMs(): Long {
        val snapshot = mutableState.value
        val elapsed = if (snapshot.playing) (SystemClock.elapsedRealtime() - lastSampleAt).coerceIn(0L, 4_000L) else 0L
        val value = lastPositionMs + elapsed
        return if (snapshot.durationMs > 0L) value.coerceAtMost(snapshot.durationMs) else value
    }

    private suspend fun command(action: suspend (DlnaRenderer) -> Unit) {
        ensureOpen()
        commandMutex.withLock {
            val renderer = mutableState.value.renderer ?: error("No DLNA renderer is connected")
            try {
                withContext(Dispatchers.IO) { action(renderer) }
                mutableState.value = mutableState.value.copy(error = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = mutableState.value.copy(error = failure.message ?: "DLNA command failed")
                throw failure
            }
        }
    }

    private fun updatePlayback(playing: Boolean) {
        if (!playing) lastPositionMs = displayedPositionMs()
        lastSampleAt = SystemClock.elapsedRealtime()
        mutableState.value = mutableState.value.copy(playing = playing, transportState = if (playing) "PLAYING" else "PAUSED_PLAYBACK", positionMs = lastPositionMs)
    }

    private suspend fun poll(renderer: DlnaRenderer) {
        var failures = 0
        while (!disposed && mutableState.value.renderer?.id == renderer.id) {
            delay(POLL_INTERVAL_MS)
            try {
                commandMutex.withLock {
                    if (mutableState.value.renderer?.id != renderer.id) return
                    val transport = withContext(Dispatchers.IO) { DlnaController.call(renderer.avTransport, "GetTransportInfo") }
                    val position = withContext(Dispatchers.IO) { DlnaController.call(renderer.avTransport, "GetPositionInfo") }
                    val state = transport["CurrentTransportState"] ?: "UNKNOWN"
                    val playing = state.equals("PLAYING", ignoreCase = true)
                    val positionMs = DlnaController.millis(position["RelTime"])
                    val durationMs = DlnaController.millis(position["TrackDuration"]).takeIf { it > 0L }
                        ?: mutableState.value.durationMs
                    lastPositionMs = positionMs
                    lastSampleAt = SystemClock.elapsedRealtime()
                    var volume = mutableState.value.volume
                    renderer.renderingControl?.let { service ->
                        volume = runCatching {
                            val result = withContext(Dispatchers.IO) { DlnaController.call(service, "GetVolume", mapOf("Channel" to "Master")) }
                            result["CurrentVolume"]?.toFloatOrNull()?.div(100f)?.coerceIn(0f, 1f)
                        }.getOrNull() ?: volume
                    }
                    mutableState.value = mutableState.value.copy(
                        transportState = state,
                        playing = playing,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        volume = volume,
                        error = null,
                    )
                    failures = 0
                    if (state.equals("STOPPED", true) && durationMs > 0L && positionMs >= durationMs - 3_000L) {
                        val mediaId = activeMediaId
                        if (endNotifiedFor != mediaId) {
                            endNotifiedFor = mediaId
                            scope.launch { runCatching { host.onRemoteTrackEnded(mediaId) } }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failures++
                mutableState.value = mutableState.value.copy(error = failure.message ?: "Renderer polling failed")
                if (failures >= MAX_POLL_FAILURES) {
                    scope.launch { disconnect(resumeLocal = true) }
                    return
                }
            }
        }
    }

    private suspend fun closeCurrentLocked(stopRenderer: Boolean) {
        polling?.cancel()
        polling = null
        val previous = mutableState.value
        if (stopRenderer && previous.renderer != null) {
            runCatching { withContext(Dispatchers.IO) { DlnaController.call(previous.renderer.avTransport, "Stop") } }
        }
        proxy?.close()
        proxy = null
        activeMediaId = null
        mutableState.value = DlnaSessionState(busy = previous.busy, error = previous.error)
        lastPositionMs = 0L
        lastSampleAt = SystemClock.elapsedRealtime()
    }

    private fun ensureOpen() {
        check(!disposed) { "DLNA session is closed" }
    }

    /** Synchronous cleanup for service teardown; use [disconnect] first if host restoration is desired. */
    override fun close() {
        if (disposed) return
        disposed = true
        polling?.cancel()
        polling = null
        proxy?.close()
        proxy = null
        scope.cancel()
        mutableState.value = DlnaSessionState()
    }

    companion object {
        private const val POLL_INTERVAL_MS = 2_000L
        private const val MAX_POLL_FAILURES = 3
    }
}
