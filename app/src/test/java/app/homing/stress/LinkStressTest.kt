package app.homing.stress

import app.homing.crypto.Identity
import app.homing.transport.Conn
import app.homing.transport.LinkStatus
import app.homing.transport.PeerLink
import app.homing.transport.PeerStore
import app.homing.transport.SocketConn
import app.homing.transport.WireMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The connection between the phones, with things going wrong around it. */
class LinkStressTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val alice = Identity.generate()
    private val bob = Identity.generate()
    private val servers = mutableListOf<ServerSocket>()

    @After
    fun tearDown() {
        scope.cancel()
        servers.forEach { it.close() }
    }

    private open class Store : PeerStore {
        val outbox = Collections.synchronizedMap(sortedMapOf<Long, ByteArray>())
        val received = Collections.synchronizedList(mutableListOf<WireMessage>())
        private val seen = Collections.synchronizedSet(mutableSetOf<Long>())
        private var nextId = 1L
        fun queue(m: WireMessage) = queue(m.encode())
        fun queue(body: ByteArray) = synchronized(outbox) { outbox[nextId++] = body }
        override suspend fun pendingAfter(afterId: Long, limit: Int) =
            synchronized(outbox) { outbox.filterKeys { it > afterId }.entries.take(limit).map { it.key to it.value } }
        override suspend fun acknowledge(ids: List<Long>) = synchronized(outbox) { ids.forEach { outbox.remove(it) } }
        override suspend fun received(remoteId: Long) = remoteId in seen
        override suspend fun markReceived(remoteId: Long) { seen += remoteId }
        override suspend fun urgentAfter(afterId: Long) = synchronized(outbox) {
            outbox.filterKeys { it > afterId }.entries.filter { (_, b) -> runCatching { WireMessage.decode(b) }.getOrNull() is WireMessage.Event }.map { it.key to it.value }
        }
        override suspend fun onLocation(message: WireMessage.Location) { received += message }
        override suspend fun onEvent(message: WireMessage.Event) { received += message }
    }

    private inner class Phone(val me: Identity, val partner: Identity, val store: Store = Store()) {
        val server = ServerSocket(0, 500, InetAddress.getLoopbackAddress()).also { servers += it }
        var partnerPort: Int? = null
        val attempts = AtomicInteger()
        val link = PeerLink(
            scope, me.x25519Private, me.x25519Public, partner.x25519Public,
            connector = {
                partnerPort?.let { attempts.incrementAndGet(); runCatching { SocketConn(Socket(InetAddress.getLoopbackAddress(), it)) as Conn }.getOrNull() }
            },
            store = store, via = "test",
        )
        init { thread(isDaemon = true) { while (true) link.onIncoming(SocketConn(runCatching { server.accept() }.getOrNull() ?: break)) } }
    }

    private suspend fun eventually(ms: Long, ok: () -> Boolean) = withTimeoutOrNull(ms) { while (!ok()) delay(50) } != null

    /** Saving the SOS fails the first time (storage full, or Homing killed half way). It must not count as delivered. */
    @Test
    fun a1_anSosThatCouldntBeSavedIsntConfirmedAndForgotten() = runBlocking {
        val failing = object : Store() {
            var failures = 1
            override suspend fun onEvent(message: WireMessage.Event) {
                if (failures-- > 0) throw IllegalStateException("database or disk is full")
                super.onEvent(message)
            }
        }
        val a = Phone(alice, bob)
        val b = Phone(bob, alice, failing)
        a.partnerPort = b.server.localPort
        a.store.queue(WireMessage.Event(0, 100_000, "sos_start"))
        a.link.start()
        eventually(40_000) { a.store.outbox.isEmpty() }
        assertTrue(
            "The sender was told the SOS arrived, but the partner's phone never handled it",
            failing.received.isNotEmpty() || a.store.outbox.isNotEmpty(),
        )
    }

    /** The partner's phone has new keys (reset or replaced), so every attempt connects and is then refused. */
    @Test
    fun b4_refusedConnectionsAreRetriedGently() = runBlocking {
        val a = Phone(alice, bob)
        val stranger = Phone(Identity.generate(), alice)
        a.partnerPort = stranger.server.localPort
        a.link.start()
        delay(5_000)
        assertTrue("${a.attempts.get()} attempts in 5 seconds", a.attempts.get() <= 3)
    }

    /** Someone who knows the address (a past partner, or whoever has the lost phone) opens connections and says nothing. */
    @Test
    fun b5_silentConnectionsDontStopThePartnerGettingThrough() = runBlocking {
        val a = Phone(alice, bob)
        val b = Phone(bob, alice)
        val idle = (1..100).map { Socket(InetAddress.getLoopbackAddress(), b.server.localPort) }
        delay(1_500)
        a.partnerPort = b.server.localPort
        a.store.queue(WireMessage.Event(0, 100_000, "sos_start"))
        // The partner's phone is a separate one, so it isn't slowed by b's threads: connect by hand.
        thread(isDaemon = true) {
            val s = Socket(InetAddress.getLoopbackAddress(), b.server.localPort)
            val session = app.homing.transport.PeerSession.connect(s.getInputStream(), s.getOutputStream(), alice.x25519Private, bob.x25519Public)
            session.send(WireMessage.Event(1, 100_000, "sos_start"))
            Thread.sleep(20_000)
        }
        val arrived = eventually(12_000) { b.store.received.isNotEmpty() }
        idle.forEach { it.close() }
        assertTrue("An SOS couldn't get in while 100 silent connections were open", arrived)
    }

    /** Offline for days, then an SOS: how much goes before it? */
    @Test
    fun b6_anSosDoesntWaitBehindOldLocations() = runBlocking {
        val a = Phone(alice, bob)
        val b = Phone(bob, alice)
        repeat(5_000) { a.store.queue(WireMessage.Location(0, it.toLong(), 51.5, -0.1, 5f, null, 80, "gps")) }
        a.store.queue(WireMessage.Event(0, 100_000, "sos_start"))
        a.partnerPort = b.server.localPort
        a.link.start()
        eventually(60_000) { b.store.received.any { it is WireMessage.Event } }
        val before = b.store.received.toList().indexOfFirst { it is WireMessage.Event }
        assertTrue("$before old locations were sent before the SOS", before in 0..200)
    }

    /** The other phone is on a version whose picture (say) this one can't read. An SOS queued after it must still arrive. */
    @Test
    fun b18_oneUnreadableMessageDoesntBlockTheSosBehindIt() = runBlocking {
        val a = Phone(alice, bob)
        val b = Phone(bob, alice)
        val picture = WireMessage.Picture(0, "avatar", 1, ByteArray(100)).encode()
        a.store.queue(picture.copyOf(picture.size - 50))
        a.store.queue(WireMessage.Event(0, 100_000, "sos_start"))
        a.partnerPort = b.server.localPort
        a.link.start()
        val arrived = eventually(10_000) { b.store.received.any { it is WireMessage.Event } }
        assertTrue("The SOS never arrives; ${a.attempts.get()} reconnections in 10 seconds", arrived)
    }

    /** A message this phone can't read arrives; it's the sender's fault, and must not cost the connection. */
    @Test
    fun b18b_anUnreadableMessageArrivingDoesntDropTheConnection() = runBlocking {
        val b = Phone(bob, alice)
        val s = Socket(InetAddress.getLoopbackAddress(), b.server.localPort)
        val session = kotlinx.coroutines.withContext(Dispatchers.IO) { app.homing.transport.PeerSession.connect(s.getInputStream(), s.getOutputStream(), alice.x25519Private, bob.x25519Public) }
        // A picture cut short, as a version with a different layout might look.
        fun part(of: Any, name: String) = of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of)!!
        val sending = part(part(session, "session"), "send")
        val sealed = sending.javaClass.methods.first { it.name == "encrypt" }.invoke(sending, ByteArray(0), WireMessage.Picture(1, "avatar", 1, ByteArray(100)).encode().copyOf(50))
        part(session, "io").let { io -> io.javaClass.methods.first { it.name == "write" }.invoke(io, sealed) }
        session.send(WireMessage.Event(2, 100_000, "sos_start"))
        assertTrue(eventually(5_000) { b.store.received.any { it is WireMessage.Event } })
        assertEquals(LinkStatus.State.CONNECTED, b.link.status.value.state)
        s.close()
    }

    /** Something that can never be handled is never confirmed, and never holds up what's behind it. */
    @Test
    fun a1b_whatCantBeHandledIsntConfirmedAndDoesntBlock() = runBlocking {
        val picky = object : Store() {
            override suspend fun onLocation(message: WireMessage.Location) = throw IllegalStateException("never works")
        }
        val a = Phone(alice, bob)
        val b = Phone(bob, alice, picky)
        a.partnerPort = b.server.localPort
        a.store.queue(WireMessage.Location(0, 1, 51.5, -0.1, 5f, null, 80, "gps"))
        a.store.queue(WireMessage.Event(0, 100_000, "sos_start"))
        a.link.start()
        assertTrue(eventually(10_000) { b.store.received.any { it is WireMessage.Event } })
        assertTrue(eventually(3_000) { a.store.outbox.size == 1 })
        assertEquals(1, a.attempts.get())
    }

    /** Connecting and dropping over and over: the status must match what's true at the end. */
    @Test
    fun b16_theStatusIsRightAfterManyDrops() = runBlocking {
        val a = Phone(alice, bob)
        val b = Phone(bob, alice)
        a.partnerPort = b.server.localPort
        b.partnerPort = a.server.localPort
        a.link.start()
        b.link.start()
        assertTrue(eventually(20_000) { a.link.status.value.state == LinkStatus.State.CONNECTED && b.link.status.value.state == LinkStatus.State.CONNECTED })
        delay(3_000)
        repeat(20) { a.store.queue(WireMessage.Event(0, it.toLong(), "e$it")); a.link.kick() }
        assertTrue(eventually(10_000) { a.store.outbox.isEmpty() })
        assertEquals(LinkStatus.State.CONNECTED, a.link.status.value.state)
        assertEquals(LinkStatus.State.CONNECTED, b.link.status.value.state)
        assertEquals(20, b.store.received.size)
    }
}
