package app.homing.transport

import app.homing.crypto.Identity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

/** An in-memory stand-in for the database. */
private class FakeStore : PeerStore {
    val outbox = Collections.synchronizedMap(sortedMapOf<Long, ByteArray>())
    val received = Collections.synchronizedList(mutableListOf<WireMessage>())
    private val seen = Collections.synchronizedSet(mutableSetOf<Long>())
    private var nextId = 1L

    fun queue(m: WireMessage) = synchronized(outbox) { outbox[nextId++] = m.encode() }

    override suspend fun pendingAfter(afterId: Long, limit: Int) =
        synchronized(outbox) { outbox.filterKeys { it > afterId }.entries.take(limit).map { it.key to it.value } }

    override suspend fun acknowledge(ids: List<Long>) = synchronized(outbox) { ids.forEach { outbox.remove(it) } }
    override suspend fun received(remoteId: Long) = remoteId in seen
    override suspend fun markReceived(remoteId: Long) { seen += remoteId }
    override suspend fun onLocation(message: WireMessage.Location) { received += message }
    override suspend fun onEvent(message: WireMessage.Event) { received += message }
}

class PeerLinkTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val alice = Identity.generate()
    private val bob = Identity.generate()
    private val servers = mutableListOf<ServerSocket>()

    @After
    fun tearDown() {
        scope.cancel()
        servers.forEach { it.close() }
    }

    /** A "phone": a PeerLink with a local listening socket standing in for its onion service. */
    private inner class Phone(val me: Identity, val partner: Identity, val store: FakeStore = FakeStore()) {
        val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress()).also { servers += it }
        var partnerPort: Int? = null
        var reachable = true
        val link = PeerLink(
            scope, me.x25519Private, me.x25519Public, partner.x25519Public,
            connector = { partnerPort?.takeIf { reachable }?.let { runCatching { SocketConn(Socket(InetAddress.getLoopbackAddress(), it)) }.getOrNull() } },
            store = store, via = "test",
        )

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    if (reachable) link.onIncoming(SocketConn(s)) else s.close()
                }
            }
        }
    }

    private fun loc(time: Long) = WireMessage.Location(0, time, 51.5, -0.12, 10f, null, 80, "gps")

    private suspend fun waitUntil(what: String, check: () -> Boolean) {
        withTimeout(20_000) { while (!check()) delay(50) }
        assertTrue(what, check())
    }

    @Test
    fun deliversBothWaysAndClearsTheOutbox() = runBlocking {
        val a = Phone(alice, bob)
        val b = Phone(bob, alice)
        a.partnerPort = b.server.localPort
        b.partnerPort = a.server.localPort
        repeat(120) { a.store.queue(loc(it.toLong())) }
        b.store.queue(WireMessage.Event(0, 5, "duress"))

        a.link.start()
        b.link.start()

        waitUntil("Bob got all of Alice's locations") { b.store.received.size == 120 }
        waitUntil("Alice got Bob's event") { a.store.received.size == 1 }
        waitUntil("Alice's outbox emptied") { a.store.outbox.isEmpty() }
        waitUntil("Bob's outbox emptied") { b.store.outbox.isEmpty() }
        assertEquals((0L until 120L).toList(), b.store.received.map { (it as WireMessage.Location).time })
        assertEquals(LinkStatus.State.CONNECTED, a.link.status.value.state)
    }

    @Test
    fun deliversMissedMessagesAfterReconnecting() = runBlocking {
        val a = Phone(alice, bob)
        val b = Phone(bob, alice)
        a.partnerPort = b.server.localPort
        b.partnerPort = a.server.localPort
        b.reachable = false
        a.store.queue(loc(1))
        a.store.queue(loc(2))
        a.link.start()
        delay(500)
        assertEquals(0, b.store.received.size)

        // Bob's phone comes back: the backlog arrives, once each.
        b.reachable = true
        b.link.start()
        a.link.kick()
        waitUntil("Backlog delivered") { b.store.received.size == 2 }
        a.store.queue(loc(3))
        a.link.kick()
        waitUntil("New message delivered") { b.store.received.size == 3 }
        delay(300)
        assertEquals(3, b.store.received.size)
    }

    @Test
    fun ignoresAPhoneWithTheWrongKey() = runBlocking {
        val mallory = Identity.generate()
        val b = Phone(bob, alice)
        val fake = Phone(mallory, bob)
        fake.partnerPort = b.server.localPort
        fake.store.queue(loc(1))
        fake.link.start()
        delay(1_500)
        assertEquals(0, b.store.received.size)
        assertTrue(fake.link.status.value.state != LinkStatus.State.CONNECTED)
    }
}

class Socks5Test {
    @Test
    fun asksTheProxyForTheOnionAddress() {
        val proxy = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        var requested: String? = null
        val t = thread {
            proxy.accept().use { s ->
                val input = DataInputStream(s.getInputStream())
                val out = s.getOutputStream()
                input.readFully(ByteArray(3))
                out.write(byteArrayOf(5, 0))
                val head = ByteArray(5).also(input::readFully)
                val name = ByteArray(head[4].toInt()).also(input::readFully)
                val port = input.readUnsignedShort()
                requested = String(name) + ":" + port
                out.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                out.write("hi".toByteArray())
                out.flush()
            }
        }
        val socket = Socks5.connect("127.0.0.1", proxy.localPort, "example2345.onion", 7319, 5_000)
        assertEquals("hi", String(ByteArray(2).also { DataInputStream(socket.getInputStream()).readFully(it) }))
        socket.close()
        t.join()
        proxy.close()
        assertEquals("example2345.onion:7319", requested)
    }
}
