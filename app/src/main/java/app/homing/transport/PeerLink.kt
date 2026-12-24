package app.homing.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Where the link keeps and delivers messages. The app backs this with the encrypted database. */
interface PeerStore {
    /** Outbox rows (id, encoded message) with ids above [afterId], oldest first. */
    suspend fun pendingAfter(afterId: Long, limit: Int): List<Pair<Long, ByteArray>>

    /** The partner confirmed these outbox rows arrived. */
    suspend fun acknowledge(ids: List<Long>)

    /** Records a partner message id. Returns false if it was already received (a resend). */
    suspend fun firstTimeReceived(remoteId: Long): Boolean

    suspend fun onLocation(message: WireMessage.Location)
    suspend fun onEvent(message: WireMessage.Event)

    /** A marked place was added, changed or deleted on the partner's phone. */
    suspend fun onPlace(message: WireMessage.Place) {}

    /** The partner's picture or an item's picture changed. */
    suspend fun onPicture(message: WireMessage.Picture) {}

    /** An item was added, changed (including who has it) or deleted on the partner's phone. */
    suspend fun onItem(message: WireMessage.Item) {}

    /** The partner corrected their timeline. */
    suspend fun onCorrection(message: WireMessage.Correction) {}
}

/** Large transfers that ride on the connection while it's up, outside the outbox: app updates. */
interface BulkPeer {
    fun onConnected(send: (WireMessage) -> Unit)

    /** Called on the receiving thread: hand the work elsewhere. */
    fun onMessage(message: WireMessage)
    fun onDisconnected(send: (WireMessage) -> Unit)
}

data class LinkStatus(
    val state: State = State.STOPPED,
    /** When anything was last heard from the partner's phone. */
    val lastContact: Long? = null,
    val via: String? = null,
    /** For diagnostics: outgoing attempts, the last thing that went wrong, incoming connections, failed handshakes. */
    val attempts: Int = 0,
    val lastAttemptAt: Long? = null,
    val lastError: String? = null,
    val incoming: Int = 0,
    val handshakeFailures: Int = 0,
) {
    enum class State { STOPPED, CONNECTING, WAITING, CONNECTED }
}

/**
 * Keeps one encrypted connection to the partner's phone and delivers the outbox over it.
 *
 * Both phones try to connect out, and also accept connections in. If both succeed at once,
 * each side keeps the session started by the phone with the lower public key, so they always
 * agree on which one to use. Unconfirmed messages are resent on the next connection, and the
 * receiver ignores anything it has already seen, so nothing is lost or stored twice.
 */
class PeerLink(
    private val scope: CoroutineScope,
    private val myPrivate: ByteArray,
    private val myPublic: ByteArray,
    private val partnerPublic: ByteArray,
    private val connector: suspend () -> Conn?,
    private val store: PeerStore,
    private val via: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val bulk: BulkPeer? = null,
) {
    private val _status = MutableStateFlow(LinkStatus())
    val status: StateFlow<LinkStatus> = _status.asStateFlow()

    private val lock = Mutex()
    private var current: Active? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null

    private inner class Active(val socket: Conn, val session: PeerSession, val initiatorKey: ByteArray) {
        @Volatile var lastHeard: Long = clock()

        val newMessages = Channel<Unit>(Channel.CONFLATED)
        @Volatile var closed = false
        fun close() {
            closed = true
            runCatching { socket.close() }
            newMessages.close()
        }
    }

    fun start() {
        if (loop != null) return
        loop = scope.launch(Dispatchers.IO) { connectLoop() }
    }

    fun stop() {
        loop?.cancel()
        loop = null
        scope.launch { lock.withLock { current?.close(); current = null } }
        _status.value = _status.value.copy(state = LinkStatus.State.STOPPED)
    }

    /**
     * During an SOS, a walk or live sharing: check the connection every 15 seconds, give up on a silent
     * one after 45 seconds, and retry every 15 seconds at most, so a dropped connection costs seconds
     * rather than minutes.
     */
    @Volatile var urgent = false
        set(value) {
            field = value
            kick()
        }

    private val keepaliveMs get() = if (urgent) URGENT_KEEPALIVE_MS else KEEPALIVE_MS
    private val silenceLimitMs get() = if (urgent) URGENT_SILENCE_MS else READ_TIMEOUT_MS.toLong()

    /** New outbox messages: send now if connected, otherwise try to connect sooner. */
    fun kick() {
        current?.newMessages?.trySend(Unit)
        wake.trySend(Unit)
    }

    /** A connection arrived from the partner (through the local onion service or another route). */
    fun onIncoming(socket: Conn) {
        _status.value = _status.value.copy(incoming = _status.value.incoming + 1)
        scope.launch(Dispatchers.IO) { runSession(socket, initiatedByMe = false) }
    }

    private suspend fun connectLoop() {
        var backoffMs = INITIAL_BACKOFF_MS
        while (scope.isActive) {
            if (current != null) {
                withTimeoutOrNull(keepaliveMs) { wake.receive() }
                continue
            }
            _status.value = _status.value.copy(
                state = LinkStatus.State.CONNECTING,
                attempts = _status.value.attempts + 1,
                lastAttemptAt = clock(),
            )
            val socket = try {
                connector()
            } catch (e: Exception) {
                _status.value = _status.value.copy(lastError = "Connect: ${describe(e)}")
                null
            }
            if (socket != null) {
                backoffMs = INITIAL_BACKOFF_MS
                runSession(socket, initiatedByMe = true)
            } else {
                if (current == null) _status.value = _status.value.copy(state = LinkStatus.State.WAITING)
                withTimeoutOrNull(backoffMs) { wake.receive() }
                backoffMs = (backoffMs * 2).coerceAtMost(if (urgent) INITIAL_BACKOFF_MS else MAX_BACKOFF_MS)
            }
        }
    }

    private suspend fun runSession(socket: Conn, initiatedByMe: Boolean) {
        val active = try {
            socket.setReadTimeout(HANDSHAKE_TIMEOUT_MS)
            val session = runInterruptible(Dispatchers.IO) {
                if (initiatedByMe) PeerSession.connect(socket.input, socket.output, myPrivate, partnerPublic)
                else PeerSession.accept(socket.input, socket.output, myPrivate, partnerPublic)
            }
            socket.setReadTimeout(READ_TIMEOUT_MS)
            Active(socket, session, if (initiatedByMe) myPublic else partnerPublic)
        } catch (e: Exception) {
            runCatching { socket.close() }
            _status.value = _status.value.copy(
                handshakeFailures = _status.value.handshakeFailures + 1,
                lastError = (if (initiatedByMe) "Handshake out: " else "Handshake in: ") + describe(e),
            )
            return
        }

        val keep = lock.withLock {
            val existing = current
            if (existing != null && !existing.closed && compare(existing.initiatorKey, active.initiatorKey) < 0) {
                false
            } else {
                existing?.close()
                current = active
                true
            }
        }
        if (!keep) {
            active.close()
            return
        }
        heard()
        _status.value = _status.value.copy(state = LinkStatus.State.CONNECTED, via = via)

        val sender = scope.launch(Dispatchers.IO) { sendLoop(active) }
        val bulkSend: (WireMessage) -> Unit = active.session::send
        bulk?.onConnected(bulkSend)
        try {
            receiveLoop(active)
        } catch (e: Exception) {
            // Connection dropped, timed out, or a message failed to decrypt: start again with a fresh session.
            _status.value = _status.value.copy(lastError = "Session ended: ${describe(e)}")
        } finally {
            sender.cancel()
            active.close()
            bulk?.onDisconnected(bulkSend)
            lock.withLock { if (current === active) current = null }
            if (current == null && _status.value.state != LinkStatus.State.STOPPED) {
                _status.value = _status.value.copy(state = LinkStatus.State.WAITING)
            }
            wake.trySend(Unit)
        }
    }

    private suspend fun sendLoop(active: Active) {
        var lastSent = 0L
        try {
            while (!active.closed) {
                val batch = store.pendingAfter(lastSent, BATCH)
                for ((id, body) in batch) {
                    active.session.send(withId(body, id))
                    lastSent = id
                }
                if (batch.size < BATCH) {
                    val woke = withTimeoutOrNull(keepaliveMs) { active.newMessages.receive() }
                    if (woke == null) active.session.send(WireMessage.Ping)
                    // Nothing back for too long: the route through Tor has probably gone. Start a fresh one.
                    if (clock() - active.lastHeard > silenceLimitMs) {
                        _status.value = _status.value.copy(lastError = "No reply for ${silenceLimitMs / 1000} s; reconnecting")
                        active.close()
                    }
                }
            }
        } catch (e: Exception) {
            active.close()
        }
    }

    private suspend fun receiveLoop(active: Active) {
        while (!active.closed) {
            val message = runInterruptible(Dispatchers.IO) { active.session.receive() }
            active.lastHeard = clock()
            heard()
            when (message) {
                is WireMessage.Location -> {
                    if (store.firstTimeReceived(message.id)) store.onLocation(message)
                    active.session.send(WireMessage.Ack(listOf(message.id)))
                }
                is WireMessage.Event -> {
                    if (store.firstTimeReceived(message.id)) store.onEvent(message)
                    active.session.send(WireMessage.Ack(listOf(message.id)))
                }
                is WireMessage.Place -> {
                    if (store.firstTimeReceived(message.id)) store.onPlace(message)
                    active.session.send(WireMessage.Ack(listOf(message.id)))
                }
                is WireMessage.Picture -> {
                    if (store.firstTimeReceived(message.id)) store.onPicture(message)
                    active.session.send(WireMessage.Ack(listOf(message.id)))
                }
                is WireMessage.Item -> {
                    if (store.firstTimeReceived(message.id)) store.onItem(message)
                    active.session.send(WireMessage.Ack(listOf(message.id)))
                }
                is WireMessage.Correction -> {
                    if (store.firstTimeReceived(message.id)) store.onCorrection(message)
                    active.session.send(WireMessage.Ack(listOf(message.id)))
                }
                is WireMessage.Ack -> store.acknowledge(message.ids)
                is WireMessage.AppVersions, is WireMessage.UpdateOffer, is WireMessage.UpdateAsk,
                is WireMessage.UpdateList, is WireMessage.UpdateChunk,
                -> bulk?.onMessage(message)
                WireMessage.Ping -> active.session.send(WireMessage.Pong)
                WireMessage.Pong, is WireMessage.Unknown -> Unit
            }
        }
        throw IOException("Session closed")
    }

    private fun heard() {
        _status.value = _status.value.copy(lastContact = clock())
    }

    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 60_000
        const val READ_TIMEOUT_MS = 180_000
        const val KEEPALIVE_MS = 60_000L
        const val URGENT_KEEPALIVE_MS = 15_000L
        const val URGENT_SILENCE_MS = 45_000L
        const val INITIAL_BACKOFF_MS = 15_000L
        const val MAX_BACKOFF_MS = 2 * 60_000L
        private const val BATCH = 50

        fun describe(e: Throwable): String = (e::class.simpleName ?: "Error") + (e.message?.let { ": ${it.take(120)}" } ?: "")

        /** Puts the outbox row id into an encoded message, so the partner can acknowledge it. */
        fun withId(body: ByteArray, id: Long): WireMessage = when (val m = WireMessage.decode(body)) {
            is WireMessage.Location -> m.copy(id = id)
            is WireMessage.Event -> m.copy(id = id)
            is WireMessage.Place -> m.copy(id = id)
            is WireMessage.Picture -> m.copy(id = id)
            is WireMessage.Item -> m.copy(id = id)
            is WireMessage.Correction -> m.copy(id = id)
            else -> m
        }

        private fun compare(a: ByteArray, b: ByteArray): Int {
            for (i in a.indices) {
                val c = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
                if (c != 0) return c
            }
            return 0
        }
    }
}
