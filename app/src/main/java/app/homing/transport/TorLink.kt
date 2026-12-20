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
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * Runs Tor inside Homing and publishes this phone's onion service.
 *
 * The partner's phone connects to our .onion address through the Tor network, and we connect to
 * theirs the same way. Neither phone learns the other's IP address, it works behind any mobile
 * network, and Tor relays only ever see encrypted traffic they can't link to either phone.
 */
class TorLink(private val context: Context, private val keys: OnionKeys, private val onIncoming: (Conn) -> Unit) {
    enum class State { OFF, STARTING, READY, FAILED }

    private val _state = MutableStateFlow(State.OFF)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _detail = MutableStateFlow("Off")
    /** A short description of what Tor is doing, for diagnostics. */
    val detail: StateFlow<String> = _detail.asStateFlow()

    private var tor: TorService? = null
    private var socksPort = 0
    private val logFile = java.io.File(java.io.File(context.filesDir, "tor"), "notices.log")
    @Volatile private var selfTestWaiting = false
    @Volatile private var selfTestArrived = false

    private val _selfTest = MutableStateFlow("not run yet")
    /** Whether this phone could reach its own onion service through the Tor network. */
    val selfTest: StateFlow<String> = _selfTest.asStateFlow()
    private var connection: ServiceConnection? = null
    private var server: LocalServerSocket? = null
    private var serverSocket: LocalSocket? = null
    @Volatile private var listening = false
    private val socketFile = java.io.File(java.io.File(context.filesDir, "tor"), "incoming.sock")
    private var serviceId: String? = null

    /** Starts Tor, waits for it to connect to the network, then publishes the onion service. */
    suspend fun start(): Boolean {
        if (_state.value == State.READY) return true
        _state.value = State.STARTING
        _detail.value = "Starting Tor"
        writeTorrc()
        val service = bind() ?: return fail("Couldn't start Tor's service")
        val control = withTimeoutOrNull(BOOTSTRAP_TIMEOUT_MS) {
            while (true) {
                val c = service.torControlConnection
                val progress = c?.let { runCatching { it.getInfo("status/bootstrap-phase") }.getOrNull() }
                if (progress != null) {
                    val pct = Regex("PROGRESS=(\\d+)").find(progress)?.groupValues?.get(1)
                    val summary = Regex("SUMMARY=\"([^\"]*)\"").find(progress)?.groupValues?.get(1)
                    _detail.value = "Tor connecting: ${pct ?: "?"}%" + (summary?.let { " ($it)" } ?: "")
                }
                if (progress != null && progress.contains("PROGRESS=100")) return@withTimeoutOrNull c
                delay(1_000)
            }
            @Suppress("UNREACHABLE_CODE") null
        } ?: return fail("Tor didn't finish connecting within 3 minutes")

        // Tor hands incoming onion connections to a local socket file rather than a TCP port: on Android,
        // Tor's connection to a loopback TCP port failed ("errno 115"), while a Unix socket avoids that path.
        val listener = runCatching { openLocalListener() }.getOrElse { return fail("Couldn't open the local socket: ${PeerLink.describe(it)}") }
        server = listener
        listening = true
        thread(name = "homing-onion-accept", isDaemon = true) {
            while (listening) {
                val socket = runCatching { listener.accept() }.getOrNull() ?: break
                if (!listening) {
                    runCatching { socket.close() }
                    break
                }
                if (selfTestWaiting) {
                    // Our own self-test arriving back through Tor, not the partner.
                    selfTestArrived = true
                    runCatching { socket.close() }
                } else {
                    onIncoming(LocalConn(socket))
                }
            }
        }
        val result = runCatching {
            control.addOnion(keys.torKeyBlob(), mapOf(ONION_PORT to "unix:${socketFile.absolutePath}"))
        }.getOrElse { return fail("Couldn't publish the onion service: ${PeerLink.describe(it)}") }
        serviceId = result["onionAddress"] ?: result["ServiceID"]
        _detail.value = "Tor ready · onion service ${serviceId?.take(6) ?: "?"}… · SOCKS port $socksPort"
        _state.value = State.READY
        return true
    }

    /** Opens a connection to the partner's onion service through Tor. Throws with the reason if it can't. */
    fun connect(onionAddress: String): Conn {
        val service = tor ?: throw java.io.IOException("Tor isn't running")
        if (_state.value != State.READY) throw java.io.IOException("Tor isn't ready (${_state.value})")
        if (OnionKeys.parse(onionAddress) == null) throw java.io.IOException("Partner's onion address is invalid")
        if (socksPort <= 0) throw java.io.IOException("Tor's SOCKS port isn't known")
        return SocketConn(Socks5.connect("127.0.0.1", socksPort, onionAddress, ONION_PORT, CONNECT_TIMEOUT_MS))
    }

    private fun openLocalListener(): LocalServerSocket {
        socketFile.parentFile?.mkdirs()
        socketFile.delete()
        val bound = LocalSocket(LocalSocket.SOCKET_STREAM)
        bound.bind(LocalSocketAddress(socketFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        serverSocket = bound
        return LocalServerSocket(bound.fileDescriptor)
    }

    private fun closeLocalListener() {
        if (!listening && server == null) return
        listening = false
        // Closing a LocalServerSocket doesn't always wake a thread blocked in accept(), so connect once to wake it.
        runCatching {
            LocalSocket().use { it.connect(LocalSocketAddress(socketFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM)) }
        }
        runCatching { server?.close() }
        runCatching { serverSocket?.close() }
        socketFile.delete()
        server = null
        serverSocket = null
    }

    /** A connection from Tor arriving on the local socket file. */
    private class LocalConn(private val socket: LocalSocket) : Conn {
        override val input get() = socket.inputStream
        override val output get() = socket.outputStream
        override fun setReadTimeout(ms: Int) {
            socket.soTimeout = ms
        }
        override fun close() = socket.close()
    }

    /**
     * Connects to this phone's own onion service through the Tor network and back. If it works, the
     * service is published and reachable; if not, the reason shows where the problem is.
     */
    suspend fun runSelfTest() {
        if (_state.value != State.READY) {
            _selfTest.value = "skipped: Tor isn't ready"
            return
        }
        _selfTest.value = "running…"
        selfTestArrived = false
        selfTestWaiting = true
        val started = System.currentTimeMillis()
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { Socks5.connect("127.0.0.1", socksPort, keys.address, ONION_PORT, CONNECT_TIMEOUT_MS).close() }
        }
        delay(1_500)
        selfTestWaiting = false
        val secs = (System.currentTimeMillis() - started) / 1000
        _selfTest.value = when {
            result.isFailure -> "failed after ${secs}s: ${PeerLink.describe(result.exceptionOrNull()!!)}"
            selfTestArrived -> "OK: reached own onion service in ${secs}s"
            else -> "connected in ${secs}s, but nothing arrived at the local listener"
        }
    }

    /**
     * Tor's own log for diagnostics, with onion and IP addresses shortened or removed: its version and
     * any warnings from the start, then the latest lines about connections and onion services.
     */
    fun recentLog(lines: Int = 30): List<String> = runCatching {
        val all = tail(logFile, 256 * 1024)
        val head = all.filter { "Tor 0." in it || "[warn]" in it || "[err]" in it }.take(8)
        val boring = listOf("Circuit build expiry", "Bootstrapped", "TLS groups")
        val recent = all.filter { line -> boring.none { it in line } }.takeLast(lines)
        (head + listOf("…") + recent).distinct().map(::redact)
    }.getOrDefault(emptyList())

    /** Whether Tor has built and is publishing this phone's onion service descriptor. */
    fun descriptorStatus(): String {
        val id = serviceId?.removeSuffix(".onion") ?: return "no onion service"
        val control = tor?.torControlConnection ?: return "Tor not connected"
        return runCatching {
            val d = control.getInfo("hs/service/desc/id/$id")
            "built (${d.length} characters)"
        }.getOrElse { "not available: ${PeerLink.describe(it)}" }
    }

    private fun tail(file: java.io.File, maxBytes: Int): List<String> {
        if (!file.exists()) return emptyList()
        java.io.RandomAccessFile(file, "r").use { raf ->
            val start = (raf.length() - maxBytes).coerceAtLeast(0)
            raf.seek(start)
            val bytes = ByteArray((raf.length() - start).toInt())
            raf.readFully(bytes)
            return String(bytes, Charsets.UTF_8).lines().filter { it.isNotBlank() }
        }
    }

    /**
     * Homing's Tor settings: its own SOCKS port with Tor's detailed error codes switched on, and Tor's
     * log written to a file on this phone (shown, shortened, in Diagnostics).
     */
    private fun writeTorrc() {
        socksPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        logFile.parentFile?.mkdirs()
        logFile.delete()
        TorService.getTorrc(context).writeText(
            "SocksPort 127.0.0.1:$socksPort ExtendedErrors\n" +
                // Temporary, while the onion connection is being diagnosed: detail for connections and onion services.
                "Log [app,edge,rend]info notice file ${logFile.absolutePath}\n",
        )
    }

    fun stop() {
        runCatching { serviceId?.let { tor?.torControlConnection?.delOnion(it) } }
        closeLocalListener()
        connection?.let { runCatching { context.unbindService(it) } }
        serviceId = null
        connection = null
        tor = null
        _state.value = State.OFF
        _detail.value = "Off"
    }

    private fun fail(reason: String): Boolean {
        stop()
        _state.value = State.FAILED
        _detail.value = reason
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
        private val ONION = Regex("[a-z2-7]{56}(\\.onion)?")
        private val IPV4 = Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b")

        fun redact(line: String): String =
            line.replace(ONION) { it.value.take(6) + "…" }.replace(IPV4, "[ip]").take(220)

        /** The port on the onion address. Both phones use the same one. */
        const val ONION_PORT = 7319
        private const val BOOTSTRAP_TIMEOUT_MS = 3 * 60_000L
        private const val CONNECT_TIMEOUT_MS = 90_000
    }
}
