package com.ljyh.mei.playback.miplay

import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A device reported by the MiPlay discovery callback. */
data class MiPlayDevice(
    val id: String,
    val name: String,
    val room: String = "",
)

/**
 * Optional MiPlay controller, independent of the app's DLNA, LAN and USB playback adapters.
 * UI-facing methods (except [cast]) must be called on the main thread.
 */
class MiPlaySession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** True only after the installed target service has returned the expected private Binder ABI. */
    var available by mutableStateOf(false)
        private set

    /** Whether the target package can currently be found through this app's PackageManager view. */
    var packageInstalled by mutableStateOf(false)
        private set

    /** True after the private client initialization callback (not merely after binding). */
    var ready by mutableStateOf(false)
        private set

    var devices by mutableStateOf<List<MiPlayDevice>>(emptyList())
        private set

    var device by mutableStateOf<MiPlayDevice?>(null)
        private set

    var busy by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** Current device volume in the normalized [0, 1] range, when known. */
    var volume by mutableStateOf<Float?>(null)
        private set

    val active: Boolean get() = device != null

    private var transport: MiPlayTransport? = null
    private var scanning = false
    private var pending: MiPlayDevice? = null
    private var connection: CompletableDeferred<Boolean>? = null
    private var initializationTimeout: Job? = null
    private var volumeJob: Job? = null
    private var desiredVolume: Float? = null
    private var closed = false

    /**
     * Call when the MiPlay panel becomes visible or hidden. Showing it checks for the Xiaomi
     * service and binds once; discovery starts only after the expected Binder ABI initializes.
     * Hiding the panel stops discovery but deliberately keeps an established route alive.
     */
    @MainThread
    fun setPanelVisible(context: Context, visible: Boolean) {
        if (closed) return
        scanning = visible
        if (!visible) {
            if (ready) transport?.scan(false)
            return
        }

        if (transport != null && error != null && !active && !busy) {
            transport?.close()
            transport = null
            available = false
            ready = false
        }
        if (transport != null) {
            if (ready) transport?.scan(true)
            return
        }

        packageInstalled = isTargetPackageInstalled(context)
        available = false
        ready = false
        if (!packageInstalled) {
            error = "未检测到小米妙播服务；此功能仅适用于提供兼容服务的设备"
            return
        }

        error = null
        devices = emptyList()
        transport = MiPlayTransport(context.applicationContext ?: context, listener)
        transport?.bind()
        initializationTimeout?.cancel()
        initializationTimeout = scope.launch {
            delay(INITIALIZATION_TIMEOUT_MS)
            if (!ready && transport != null) error = "等待小米妙播服务初始化超时"
        }
    }

    private fun isTargetPackageInstalled(context: Context): Boolean = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(SERVICE_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    private val listener = object : MiPlayTransport.Listener {
        override fun onCompatible() {
            available = packageInstalled
            if (!available) error = "小米妙播服务包不可见或已卸载"
        }

        override fun onReady() {
            ready = true
            available = packageInstalled
            error = null
            initializationTimeout?.cancel()
            if (scanning) transport?.scan(true)
        }

        override fun onDevice(id: String, name: String, room: String?) {
            val found = MiPlayDevice(id = id, name = name, room = room.orEmpty())
            devices = devices.filterNot { it.id == id } + found
            if (device?.id == id) device = found
        }

        override fun onLost(id: String?) {
            devices = devices.filterNot { it.id == id }
            // Discovery loss alone does not tear down an established route.
        }

        override fun onConnection(id: String?, state: Int) {
            if (pending?.id == id) {
                if (state == CONNECTED_STATE) {
                    device = pending
                    volume = null
                    id?.let { transport?.queryVolume(it) }
                    connection?.complete(true)
                } else if (state == DISCONNECTED_STATE || state < 0) {
                    error = "小米妙播设备连接失败（$state）"
                    connection?.complete(false)
                }
            } else if (device?.id == id && state != CONNECTED_STATE) {
                device = null
                volume = null
                error = "小米妙播设备已断开（$state）"
            }
        }

        override fun onVolume(id: String?, volume: Double) {
            if (device?.id == id) this@MiPlaySession.volume = (volume / 100.0).toFloat().coerceIn(0f, 1f)
        }

        override fun onError(message: String) {
            error = message
            connection?.complete(false)
            if (!ready) initializationTimeout?.cancel()
            if (message.contains("服务已断开") || message.contains("底层服务已断开")) {
                available = false
                ready = false
                initializationTimeout?.cancel()
                device = null
                volume = null
            }
        }

        override fun onIncompatible(message: String) {
            available = false
            ready = false
            error = message
            initializationTimeout?.cancel()
            connection?.complete(false)
            // The package may exist on non-compatible Xiaomi/MIUI builds; do not keep a bad bind.
            transport?.close()
            transport = null
        }
    }

    /** Request a route and return true only after a matching connected-state callback arrives. */
    suspend fun cast(target: MiPlayDevice): Boolean = withContext(Dispatchers.Main.immediate) {
        if (closed || !ready || busy || target.id.isBlank()) return@withContext false
        if (device?.id == target.id) return@withContext true

        busy = true
        error = null
        val result = CompletableDeferred<Boolean>()
        var confirmed = false
        try {
            disconnect()
            pending = target
            connection = result
            transport?.play(target.id)
            val connected = withTimeoutOrNull(CONNECTION_TIMEOUT_MS) { result.await() } == true
            confirmed = connected
            if (!connected) {
                transport?.stop(target.id)
                if (device?.id == target.id) device = null
                if (error == null) error = "小米妙播设备未在超时前确认连接"
            }
            connected
        } finally {
            if (!result.isCompleted) transport?.stop(target.id)
            if (!confirmed && device?.id == target.id) {
                device = null
                volume = null
            }
            pending = null
            connection = null
            busy = false
        }
    }

    /** Stop pending/current MiPlay routes and clear local route state. */
    @MainThread
    fun disconnect() {
        pending?.let { transport?.stop(it.id) }
        device?.takeUnless { it.id == pending?.id }?.let { transport?.stop(it.id) }
        pending = null
        device = null
        volume = null
        connection?.complete(false)
        volumeJob?.cancel()
        desiredVolume = null
    }

    /** Set normalized volume [0, 1]; updates are coalesced to avoid flooding the private Binder. */
    @MainThread
    fun changeVolume(value: Float) {
        if (!active || closed) return
        val clamped = value.coerceIn(0f, 1f)
        volume = clamped
        desiredVolume = clamped
        if (volumeJob?.isActive == true) return
        volumeJob = scope.launch {
            while (desiredVolume != null) {
                val currentDevice = device ?: break
                val next = desiredVolume ?: break
                desiredVolume = null
                transport?.setVolume(currentDevice.id, next.toDouble() * 100.0)
                delay(VOLUME_COALESCE_MS)
            }
        }
    }

    /** Release the private client registration, Binder and coroutine jobs. */
    @MainThread
    fun close() {
        if (closed) return
        disconnect()
        closed = true
        initializationTimeout?.cancel()
        volumeJob?.cancel()
        transport?.close()
        transport = null
        ready = false
        available = false
        scope.cancel()
    }

    private companion object {
        const val SERVICE_PACKAGE = "com.milink.service"
        const val INITIALIZATION_TIMEOUT_MS = 15_000L
        const val CONNECTION_TIMEOUT_MS = 15_000L
        const val VOLUME_COALESCE_MS = 100L
        const val CONNECTED_STATE = 1
        const val DISCONNECTED_STATE = 0
    }
}
