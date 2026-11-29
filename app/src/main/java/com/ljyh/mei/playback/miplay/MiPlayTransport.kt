package com.ljyh.mei.playback.miplay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.RemoteException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Private Xiaomi MiPlay audio-client Binder adapter.
 *
 * This is intentionally an optional runtime integration: callers must not treat an installed
 * package as support until [Listener.onCompatible] is delivered after descriptor validation.
 */
internal class MiPlayTransport(
    context: Context,
    private val listener: Listener,
) : AutoCloseable {
    internal interface Listener {
        fun onCompatible()
        fun onReady()
        fun onDevice(id: String, name: String, room: String?)
        fun onLost(id: String?)
        fun onConnection(id: String?, state: Int)
        fun onVolume(id: String?, volume: Double)
        fun onError(message: String)
        fun onIncompatible(message: String)
    }

    private fun interface ParcelWriter {
        fun write(parcel: Parcel)
    }

    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "MiPlay-Binder").apply { isDaemon = true }
    }

    @Volatile private var remote: IBinder? = null
    @Volatile private var closed = false
    @Volatile private var bound = false

    private fun post(action: () -> Unit) {
        mainHandler.post { if (!closed) action() }
    }

    private val deathRecipient = IBinder.DeathRecipient {
        remote = null
        post {
            listener.onError("小米妙播服务已断开")
        }
    }

    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                reply?.writeString(CALLBACK_DESCRIPTOR)
                return true
            }
            if (code !in 1..60) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CALLBACK_DESCRIPTOR)
            try {
                when (code) {
                    1 -> post { listener.onReady() }
                    2 -> post { listener.onError("小米妙播初始化失败，请先完成系统互联服务的初始化") }
                    3, 4, 21, 22 -> {
                        if (data.readInt() != 0) {
                            val id = data.readString()
                            val name = data.readString()
                            data.readInt() // isGroup
                            data.readString()
                            data.readString()
                            data.readString() // P2P/control-center MAC, ABI layout varies by callback
                            val room = data.readString()
                            if (!id.isNullOrEmpty()) {
                                post { listener.onDevice(id, name ?: "MiPlay", room) }
                            }
                        }
                    }
                    5 -> {
                        val id = data.readString()
                        post { listener.onLost(id) }
                    }
                    7 -> {
                        val id = data.readString()
                        val state = data.readInt()
                        post { listener.onConnection(id, state) }
                    }
                    13, 14 -> {
                        val values = data.readHashMap(javaClass.classLoader)
                        values?.forEach { (key, value) ->
                            if (key is String && value is Number) {
                                val volume = value.toDouble()
                                post { listener.onVolume(key, volume) }
                            }
                        }
                    }
                    34 -> post { listener.onError("小米妙播底层服务已断开") }
                    // Optional callbacks are acknowledged without loading Xiaomi parcelable classes.
                    else -> Unit
                }
                reply?.writeNoException()
            } catch (error: RuntimeException) {
                post { listener.onError("小米妙播回调格式不兼容：${error.javaClass.simpleName}") }
                reply?.writeException(error)
            }
            return true
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (closed) return
            submit {
                val descriptor = try {
                    binder.interfaceDescriptor
                } catch (error: Exception) {
                    reportError("无法读取小米妙播服务接口：${error.message ?: error.javaClass.simpleName}")
                    return@submit
                }
                if (descriptor != CLIENT_DESCRIPTOR) {
                    post { listener.onIncompatible("小米妙播接口 ABI 不兼容（$descriptor）") }
                    return@submit
                }
                try {
                    binder.linkToDeath(deathRecipient, 0)
                    remote = binder
                    post { listener.onCompatible() }
                    transact(TRANSACTION_INIT) { parcel ->
                        parcel.writeString(appContext.packageName)
                        parcel.writeStrongBinder(callback)
                        parcel.writeString("")
                    }
                } catch (error: Exception) {
                    remote = null
                    reportError("小米妙播服务初始化失败：${error.message ?: error.javaClass.simpleName}")
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = handleServiceDeath()

        override fun onBindingDied(name: ComponentName) = handleServiceDeath()

        override fun onNullBinding(name: ComponentName) {
            post { listener.onError("小米妙播服务未提供客户端接口") }
        }
    }

    private fun handleServiceDeath() {
        remote = null
        post { listener.onError("小米妙播服务已断开") }
    }

    private fun reportError(message: String) = post { listener.onError(message) }

    private fun submit(task: () -> Unit) {
        if (closed) return
        try {
            worker.execute {
                if (!closed) {
                    try {
                        task()
                    } catch (error: Exception) {
                        reportError(error.message ?: error.javaClass.simpleName)
                    }
                }
            }
        } catch (error: RuntimeException) {
            if (!closed) reportError(error.message ?: "小米妙播工作线程不可用")
        }
    }

    @Throws(RemoteException::class)
    private fun transact(code: Int, writer: ParcelWriter = ParcelWriter {}) : Int {
        val binder = remote ?: throw RemoteException("小米妙播服务未连接")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(CLIENT_DESCRIPTOR)
            writer.write(data)
            if (!binder.transact(code, data, reply, 0)) {
                throw RemoteException("小米妙播不支持调用 $code")
            }
            reply.readException()
            val result = reply.readInt()
            if (result < 0) throw RemoteException("小米妙播调用失败（$code: $result）")
            return result
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    fun bind() {
        if (bound || closed) return
        val intent = Intent(SERVICE_ACTION).setComponent(ComponentName(SERVICE_PACKAGE, SERVICE_CLASS))
        try {
            bound = appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            if (!bound) post { listener.onError("无法绑定小米妙播音频服务") }
        } catch (error: RuntimeException) {
            post { listener.onError("绑定小米妙播服务失败：${error.message ?: error.javaClass.simpleName}") }
        }
    }

    fun scan(enabled: Boolean) = submit {
        transact(if (enabled) TRANSACTION_START_SCAN else TRANSACTION_STOP_SCAN) { parcel ->
            if (enabled) parcel.writeInt(SCAN_MODE)
        }
    }

    /** Starts routing the app's current audio through Xiaomi's own capture/transport service. */
    fun play(id: String) = submit {
        transact(TRANSACTION_PLAY) { parcel ->
            parcel.writeStringArray(arrayOf(id))
            parcel.writeString("")
        }
    }

    fun stop(id: String) = submit {
        transact(TRANSACTION_STOP) { it.writeStringArray(arrayOf(id)) }
    }

    fun setVolume(id: String, volumePercent: Double) = submit {
        transact(TRANSACTION_SET_VOLUME) { parcel ->
            parcel.writeStringArray(arrayOf(id))
            parcel.writeInt(volumePercent.toInt().coerceIn(0, 100))
        }
    }

    fun queryVolume(id: String) = submit {
        transact(TRANSACTION_QUERY_VOLUME) { it.writeStringArray(arrayOf(id)) }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            worker.execute {
                val binder = remote
                if (binder != null) {
                    try {
                        val data = Parcel.obtain()
                        val reply = Parcel.obtain()
                        try {
                            data.writeInterfaceToken(CLIENT_DESCRIPTOR)
                            data.writeString(appContext.packageName)
                            if (binder.transact(TRANSACTION_RELEASE, data, reply, 0)) reply.readException()
                        } finally {
                            reply.recycle()
                            data.recycle()
                        }
                    } catch (_: Exception) {
                        // Service may already be gone.
                    }
                    try {
                        binder.unlinkToDeath(deathRecipient, 0)
                    } catch (_: RuntimeException) {
                        // Binder may already have died.
                    }
                }
                remote = null
            }
            worker.shutdown()
        } catch (_: RuntimeException) {
            worker.shutdownNow()
        }
        if (bound) {
            try {
                appContext.unbindService(serviceConnection)
            } catch (_: RuntimeException) {
                // The ROM may already have removed the binding.
            }
            bound = false
        }
    }

    private companion object {
        const val SERVICE_PACKAGE = "com.milink.service"
        const val SERVICE_CLASS = "com.xiaomi.miplay.mylibrary.MiPlayAudioService"
        const val SERVICE_ACTION = "com.xiaomi.miplay.action.MIPLAY_AUDIO_CLIENT_SERVICE"
        const val CLIENT_DESCRIPTOR = "com.xiaomi.miplay.audioclient.IMiPlayClient"
        const val CALLBACK_DESCRIPTOR = "com.xiaomi.miplay.audioclient.IMiPlayClientCallback"
        const val TRANSACTION_INIT = 1
        const val TRANSACTION_RELEASE = 2
        const val TRANSACTION_START_SCAN = 3
        const val TRANSACTION_STOP_SCAN = 4
        const val TRANSACTION_PLAY = 6
        const val TRANSACTION_STOP = 7
        const val TRANSACTION_SET_VOLUME = 17
        const val TRANSACTION_QUERY_VOLUME = 18
        const val SCAN_MODE = 2
    }
}
