package com.ljyh.mei.playback.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Bounded SSDP discovery for UPnP MediaRenderer devices only. */
object DlnaDiscovery {
    private val scanLock = kotlinx.coroutines.sync.Mutex()
    private const val MAX_PACKET_BYTES = 8 * 1024
    private const val MAX_LOCATIONS = 48
    private const val MAX_SCAN_MS = 8_000L

    suspend fun scan(
        context: Context,
        durationMs: Long = 3_000L,
        maxDevices: Int = 32,
    ): List<DlnaRenderer> = scanLock.withLock {
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = runCatching {
                wifi?.createMulticastLock("MeiloX-DLNA")?.apply { setReferenceCounted(false) }
            }.getOrNull()
            val results = linkedSetOf<String>()
            try {
                runCatching { lock?.acquire() }
                DatagramSocket().use { socket ->
                    socket.soTimeout = 200
                    val multicast = InetAddress.getByName("239.255.255.250")
                    listOf("urn:schemas-upnp-org:device:MediaRenderer:1", "ssdp:all").forEach { target ->
                        val request = ("M-SEARCH * HTTP/1.1\r\n" +
                            "HOST: 239.255.255.250:1900\r\n" +
                            "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $target\r\n" +
                            "USER-AGENT: MeiloX/1.0 UPnP/1.1\r\n\r\n").toByteArray(Charsets.US_ASCII)
                        socket.send(DatagramPacket(request, request.size, multicast, 1900))
                    }
                    val until = SystemClock.elapsedRealtime() + durationMs.coerceIn(250L, MAX_SCAN_MS)
                    while (SystemClock.elapsedRealtime() < until && results.size < MAX_LOCATIONS) {
                        coroutineContext.ensureActive()
                        val packet = DatagramPacket(ByteArray(MAX_PACKET_BYTES), MAX_PACKET_BYTES)
                        try {
                            socket.receive(packet)
                            val response = String(packet.data, 0, packet.length, Charsets.ISO_8859_1)
                            val location = location(response) ?: continue
                            val uri = runCatching { URI(location) }.getOrNull() ?: continue
                            val peer = runCatching { InetAddress.getByName(uri.host) }.getOrNull() ?: continue
                            if (DlnaNetwork.isLanAddress(peer)) results += location
                        } catch (_: SocketTimeoutException) {
                            // Poll cancellation at the next bounded receive interval.
                        }
                    }
                }
                val limit = maxDevices.coerceIn(1, 64)
                val semaphore = Semaphore(4)
                coroutineScope {
                    results.take(MAX_LOCATIONS).map { endpoint -> async {
                        semaphore.withPermitCompat {
                            runCatching {
                                val response = DlnaHttp.request(endpoint)
                                if (response.code != 200) emptyList()
                                else DlnaXml.devices(response.text, endpoint)
                            }.getOrDefault(emptyList())
                        }
                    } }.awaitAll().flatten().distinctBy { it.id }.take(limit)
                }
            } finally {
                if (runCatching { lock?.isHeld == true }.getOrDefault(false)) runCatching { lock?.release() }
            }
        }
    }

    internal fun location(response: String): String? {
        val status = response.lineSequence().firstOrNull().orEmpty()
        if (!status.startsWith("HTTP/1.") || status.split(' ').getOrNull(1) != "200") return null
        val value = response.lineSequence().drop(1).firstOrNull {
            it.substringBefore(':').equals("location", ignoreCase = true)
        }?.substringAfter(':')?.trim()?.takeIf { it.length <= 4_096 } ?: return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", true) || uri.host.isNullOrBlank() || uri.userInfo != null || uri.fragment != null) return null
        return uri.toASCIIString()
    }
}

private suspend inline fun <T> Semaphore.withPermitCompat(crossinline block: suspend () -> T): T {
    acquire()
    try { return block() } finally { release() }
}
