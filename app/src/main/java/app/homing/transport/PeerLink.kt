package app.homing.transport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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

    /** What shouldn't wait behind a long backlog above [afterId]: an SOS and the latest position. */
    suspend fun urgentAfter(afterId: Long): List<Pair<Long, ByteArray>> = emptyList()

    /** Whether a partner message id has already been handled (this is a resend). */
    suspend fun received(remoteId: Long): Boolean

    /** Records a partner message id, once it's been handled. */
    suspend fun markReceived(remoteId: Long)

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
    suspend fun onClosedRoad(message: WireMessage.ClosedRoad) {}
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
    private val maxBackoffMs: Long = MAX_BACKOFF_MS,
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
        _status.update { it.copy(state = LinkStatus.State.STOPPED) }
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

    /** Incoming connections that haven't proved who they are yet, oldest first. */
    private val unproven = ArrayDeque<Conn>()

    /**
     * A connection arrived from the partner (through the local onion service or another route). Anyone who
     * knows the address can open one and say nothing, so only a few may wait: the oldest makes room.
     */
    fun onIncoming(socket: Conn) {
        synchronized(unproven) {
            unproven.addLast(socket)
            if (unproven.size > MAX_UNPROVEN) unproven.removeFirst() else null
        }?.let { runCatching { it.close() } }
        _status.update { it.copy(incoming = it.incoming + 1) }
        scope.launch(Dispatchers.IO) { runSession(socket, initiatedByMe = false) }
    }

    private suspend fun connectLoop() {
        var backoffMs = INITIAL_BACKOFF_MS
        while (scope.isActive) {
            if (current != null) {
                withTimeoutOrNull(keepaliveMs) { wake.receive() }
                continue
            }
            _status.update { it.copy(
                state = LinkStatus.State.CONNECTING,
                attempts = it.attempts + 1,
                lastAttemptAt = clock(),
            ) }
            val socket = try {
                connector()
            } catch (e: Exception) {
                _status.update { it.copy(lastError = "Connect: ${describe(e)}") }
                null
            }
            val began = clock()
            if (socket != null && runSession(socket, initiatedByMe = true)) {
                backoffMs = INITIAL_BACKOFF_MS
                // Dropped as soon as it was made: don't hammer.
                if (current == null && clock() - began < QUICK_DROP_MS) delay(QUICK_DROP_WAIT_MS)
            } else {
                if (current == null) _status.update { it.copy(state = LinkStatus.State.WAITING) }
                withTimeoutOrNull(backoffMs) { wake.receive() }
                backoffMs = (backoffMs * 2).coerceAtMost(if (urgent) INITIAL_BACKOFF_MS else maxBackoffMs)
            }
        }
    }

    /** Returns whether the other end proved to be the partner's phone; if not, there's no point rushing back. */
    private suspend fun runSession(socket: Conn, initiatedByMe: Boolean): Boolean {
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
            _status.update { it.copy(
                handshakeFailures = it.handshakeFailures + 1,
                lastError = (if (initiatedByMe) "Handshake out: " else "Handshake in: ") + describe(e),
            ) }
            return false
        } finally {
            synchronized(unproven) { unproven.remove(socket) }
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
            return true
        }
        heard()
        _status.update { it.copy(state = LinkStatus.State.CONNECTED, via = via) }

        val sender = scope.launch(Dispatchers.IO) { sendLoop(active) }
        val bulkSend: (WireMessage) -> Unit = active.session::send
        bulk?.onConnected(bulkSend)
        try {
            receiveLoop(active)
        } catch (e: Exception) {
            // Connection dropped, timed out, or a message failed to decrypt: start again with a fresh session.
            _status.update { it.copy(lastError = "Session ended: ${describe(e)}") }
        } finally {
            sender.cancel()
            active.close()
            bulk?.onDisconnected(bulkSend)
            lock.withLock { if (current === active) current = null }
            if (current == null && _status.value.state != LinkStatus.State.STOPPED) {
                _status.update { it.copy(state = LinkStatus.State.WAITING) }
            }
            wake.trySend(Unit)
        }
        return true
    }

    private suspend fun sendLoop(active: Active) {
        var lastSent = 0L
        val sentEarly = HashSet<Long>()
        try {
            while (!active.closed) {
                val batch = store.pendingAfter(lastSent, BATCH)
                // A long backlog: anything urgent goes first, and gets checked for again after every batch.
                if (batch.size == BATCH) {
                    store.urgentAfter(lastSent).filter { sentEarly.add(it.first) }.forEach { (id, body) -> sendOne(active, id, body) }
                }
                for ((id, body) in batch) {
                    if (!sentEarly.remove(id)) sendOne(active, id, body)
                    lastSent = id
                }
                if (batch.size < BATCH) {
                    val woke = withTimeoutOrNull(keepaliveMs) { active.newMessages.receive() }
                    if (woke == null) active.session.send(WireMessage.Ping)
                    // Nothing back for too long: the route through Tor has probably gone. Start a fresh one.
                    if (clock() - active.lastHeard > silenceLimitMs) {
                        _status.update { it.copy(lastError = "No reply for ${silenceLimitMs / 1000} s; reconnecting") }
                        active.close()
                    }
                }
            }
        } catch (e: Exception) {
            active.close()
        }
    }

    private fun sendOne(active: Active, id: Long, body: ByteArray) {
        // Written by an older version and no longer readable: left out, so it can't hold up the rest.
        val message = runCatching { withId(body, id) }.getOrNull() ?: return
        active.session.send(message)
    }

    /**
     * Handles a message, then records it, then confirms it, in that order: if this phone stops half way,
     * the message is sent again. One that can't be handled isn't confirmed, and doesn't hold up the rest.
     */
    private suspend fun take(active: Active, id: Long, tries: Int = 1, handle: suspend () -> Unit) {
        try {
            if (!store.received(id)) {
                for (attempt in 1..tries) {
                    try {
                        handle()
                        break
                    } catch (e: Exception) {
                        if (e is CancellationException || attempt == tries) throw e
                        delay(500)
                    }
                }
                store.markReceived(id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _status.update { it.copy(lastError = "Handling: ${describe(e)}") }
            return
        }
        active.session.send(WireMessage.Ack(listOf(id)))
    }

    private suspend fun receiveLoop(active: Active) {
        while (!active.closed) {
            val message = runInterruptible(Dispatchers.IO) { active.session.receive() }
            active.lastHeard = clock()
            heard()
            when (message) {
                is WireMessage.Location -> take(active, message.id) { store.onLocation(message) }
                is WireMessage.Event -> take(active, message.id, tries = 3) { store.onEvent(message) }
                is WireMessage.Place -> take(active, message.id) { store.onPlace(message) }
                is WireMessage.Picture -> take(active, message.id) { store.onPicture(message) }
                is WireMessage.Item -> take(active, message.id) { store.onItem(message) }
                is WireMessage.Correction -> take(active, message.id) { store.onCorrection(message) }
                is WireMessage.ClosedRoad -> take(active, message.id) { store.onClosedRoad(message) }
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
        _status.update { it.copy(lastContact = clock()) }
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
        private const val MAX_UNPROVEN = 8
        private const val QUICK_DROP_MS = 5_000L
        private const val QUICK_DROP_WAIT_MS = 2_000L

        fun describe(e: Throwable): String = (e::class.simpleName ?: "Error") + (e.message?.let { ": ${it.take(120)}" } ?: "")

        /** Puts the outbox row id into an encoded message, so the partner can acknowledge it. */
        fun withId(body: ByteArray, id: Long): WireMessage = when (val m = WireMessage.decode(body)) {
            is WireMessage.Location -> m.copy(id = id)
            is WireMessage.Event -> m.copy(id = id)
            is WireMessage.Place -> m.copy(id = id)
            is WireMessage.Picture -> m.copy(id = id)
            is WireMessage.Item -> m.copy(id = id)
            is WireMessage.Correction -> m.copy(id = id)
            is WireMessage.ClosedRoad -> m.copy(id = id)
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
