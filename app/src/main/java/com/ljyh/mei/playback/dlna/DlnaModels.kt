package com.ljyh.mei.playback.dlna

import java.net.InetAddress

/** A source snapshot supplied by the host. Call [DlnaPlaybackHost.currentSource] again to refresh expiring URLs. */
data class DlnaMediaSource(
    val uri: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String = "audio/mpeg",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artwork: String? = null,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val mediaId: String = "",
)

/** Renderer endpoint information discovered from an UPnP device description. */
data class DlnaRenderer internal constructor(
    val id: String,
    val name: String,
    val manufacturer: String,
    val model: String,
    val location: String,
    val address: InetAddress,
    internal val avTransport: DlnaService,
    internal val renderingControl: DlnaService?,
)

internal data class DlnaService(val type: String, val controlUrl: String)

/** Immutable state intended to be collected by Compose with collectAsState(). */
data class DlnaSessionState(
    val renderer: DlnaRenderer? = null,
    val busy: Boolean = false,
    val transportState: String = "NO_MEDIA_PRESENT",
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float? = null,
    val error: String? = null,
) {
    val connected: Boolean get() = renderer != null
}

/**
 * Narrow integration seam for MusicService (or another playback owner).
 * The host must return a current, usable source when asked. The proxy asks again for every
 * renderer GET/HEAD, so the host can refresh expiring/signed URLs before returning it.
 */
interface DlnaPlaybackHost {
    suspend fun currentSource(): DlnaMediaSource?

    /** Called after the renderer has accepted the media; hosts normally pause local output here. */
    suspend fun onRemotePlaybackStarted(source: DlnaMediaSource)

    /** Called after disconnect. Hosts may restore local playback at [positionMs] if requested. */
    suspend fun onRemotePlaybackEnded(
        resumeLocal: Boolean,
        positionMs: Long,
        wasPlaying: Boolean,
    )

    /** Informational hook for renderer end-of-track; this layer does not own or advance a queue. */
    suspend fun onRemoteTrackEnded(mediaId: String?) = Unit
}
