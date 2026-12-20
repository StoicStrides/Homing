package app.homing.transport

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.torproject.jni.TorService
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * Runs Tor inside Homing and publishes this phone's onion service.
 *
 * The partner's phone connects to our .onion address through the Tor network, and we connect to
 * theirs the same way. Neither phone learns the other's IP address, it works behind any mobile
 * network, and Tor relays only ever see encrypted traffic they can't link to either phone.
 */
class TorLink(private val context: Context, private val keys: OnionKeys, private val onIncoming: (Socket) -> Unit) {
    enum class State { OFF, STARTING, READY, FAILED }

    private val _state = MutableStateFlow(State.OFF)
    val state: StateFlow<State> = _state.asStateFlow()

    private var tor: TorService? = null
    private var connection: ServiceConnection? = null
    private var server: ServerSocket? = null
    private var serviceId: String? = null

    /** Starts Tor, waits for it to connect to the network, then publishes the onion service. */
    suspend fun start(): Boolean {
        if (_state.value == State.READY) return true
        _state.value = State.STARTING
        val service = bind() ?: return fail()
        val control = withTimeoutOrNull(BOOTSTRAP_TIMEOUT_MS) {
            while (true) {
                val c = service.torControlConnection
                val progress = c?.let { runCatching { it.getInfo("status/bootstrap-phase") }.getOrNull() }
                if (progress != null && progress.contains("PROGRESS=100")) return@withTimeoutOrNull c
                delay(1_000)
            }
            @Suppress("UNREACHABLE_CODE") null
        } ?: return fail()

        val listener = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        server = listener
        thread(name = "homing-onion-accept", isDaemon = true) {
            while (!listener.isClosed) {
                val socket = runCatching { listener.accept() }.getOrNull() ?: break
                onIncoming(socket)
            }
        }
        val result = runCatching {
            control.addOnion(keys.torKeyBlob(), mapOf(ONION_PORT to "127.0.0.1:${listener.localPort}"))
        }.getOrNull() ?: return fail()
        serviceId = result["onionAddress"]
        _state.value = State.READY
        return true
    }

    /** Opens a connection to the partner's onion service through Tor, or returns null if it can't. */
    fun connect(onionAddress: String): Socket? {
        val service = tor ?: return null
        if (_state.value != State.READY || OnionKeys.parse(onionAddress) == null) return null
        return runCatching { Socks5.connect("127.0.0.1", service.socksPort, onionAddress, ONION_PORT, CONNECT_TIMEOUT_MS) }.getOrNull()
    }

    fun stop() {
        runCatching { serviceId?.let { tor?.torControlConnection?.delOnion(it) } }
        runCatching { server?.close() }
        connection?.let { runCatching { context.unbindService(it) } }
        server = null
        serviceId = null
        connection = null
        tor = null
        _state.value = State.OFF
    }

    private fun fail(): Boolean {
        stop()
        _state.value = State.FAILED
        return false
    }

    private suspend fun bind(): TorService? = withTimeoutOrNull(30_000) {
        suspendCancellableCoroutine { cont ->
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    val service = (binder as? TorService.LocalBinder)?.service
                    tor = service
                    if (cont.isActive) cont.resume(service)
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    tor = null
                    _state.value = State.FAILED
                }
            }
            connection = conn
            if (!context.bindService(Intent(context, TorService::class.java), conn, Context.BIND_AUTO_CREATE)) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    companion object {
        /** The port on the onion address. Both phones use the same one. */
        const val ONION_PORT = 7319
        private const val BOOTSTRAP_TIMEOUT_MS = 3 * 60_000L
        private const val CONNECT_TIMEOUT_MS = 90_000
    }
}
