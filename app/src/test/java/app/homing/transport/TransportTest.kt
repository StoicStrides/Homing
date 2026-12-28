package app.homing.transport

import app.homing.crypto.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class OnionKeysTest {
    @Test
    fun parsesARealOnionAddress() {
        // DuckDuckGo's published onion address: a real v3 address with a valid checksum.
        val ddg = "duckduckgogg42xjoc72x3sjasowoarfbgcmvfimaftt6twagswzczad.onion"
        val key = OnionKeys.parse(ddg)
        assertNotNull(key)
        assertEquals(ddg, OnionKeys.addressFor(key!!))
    }

    @Test
    fun rejectsBadAddresses() {
        assertNull(OnionKeys.parse("duckduckgogg42xjoc72x3sjasowoarfbgcmvfimaftt6twagswzczae.onion")) // checksum
        assertNull(OnionKeys.parse("tooshort.onion"))
        assertNull(OnionKeys.parse("duckduckgogg42xjoc72x3sjasowoarfbgcmvfimaftt6twagswzcza1.onion")) // not base32
    }

    @Test
    fun generatedKeysRoundTrip() {
        val keys = OnionKeys.generate()
        assertEquals(62, keys.address.length)
        assertTrue(OnionKeys.parse(keys.address)!!.contentEquals(keys.publicKey))
        val blob = keys.torKeyBlob()
        assertTrue(blob.startsWith("ED25519-V3:"))
        assertEquals(64, Base64.getDecoder().decode(blob.removePrefix("ED25519-V3:")).size)
    }
}

class WireMessageTest {
    @Test
    fun messagesRoundTrip() {
        val messages = listOf(
            WireMessage.Location(7, 1_766_000_000_000, 51.5007, -0.1246, 8.5f, 1.4f, 64, "gps"),
            WireMessage.Location(8, 1_766_000_090_000, 51.5, -0.12, 300f, null, 15, "passive"),
            WireMessage.Ack(listOf(1, 2, 3, Long.MAX_VALUE)),
            WireMessage.Event(9, 1_766_000_100_000, "duress"),
            WireMessage.Place(10, "3f2b8c1e-home", "Home ♥", 51.5, -0.12, 120, 1_766_000_200_000, deleted = false),
            WireMessage.Place(11, "3f2b8c1e-home", "", 0.0, 0.0, 0, 1_766_000_300_000, deleted = true),
            WireMessage.Place(
                12, "work", "Work", 51.5, -0.12, 120, 1_766_000_400_000, deleted = false,
                extraAreas = listOf(app.homing.places.Circle(51.501, -0.121, 60), app.homing.places.Circle(51.502, -0.119, 80)),
            ),
            WireMessage.Picture(13, "avatar", 1_766_000_500_000, ByteArray(30_000) { it.toByte() }),
            WireMessage.Item(14, "keys", "House keys", "🔑", WireMessage.HOLDER_SENDER, "", Double.NaN, Double.NaN, true, false, 1_766_000_600_000, false),
            WireMessage.Item(15, "bike", "Bike lock", "🚲", WireMessage.HOLDER_NONE, "home", 51.5, -0.12, false, true, 1_766_000_700_000, false),
            WireMessage.ClosedRoad(18, "r1", 51.5, -0.12, 1_766_000_800_000, true),
            WireMessage.Correction(16, "c1", 1_766_000_000_000, 1_766_000_600_000, "home", 1_766_000_700_000, false),
            WireMessage.Correction(17, "c2", 1_766_000_000_000, 1_766_000_600_000, "", 1_766_000_800_000, true, senderTimeline = false, spotLat = 51.5, spotLon = -0.12),
            WireMessage.Ping,
            WireMessage.Pong,
        )
        for (m in messages) assertEquals(m, WireMessage.decode(m.encode()))
    }

    @Test
    fun unknownTypesAreTolerated() {
        assertEquals(WireMessage.Unknown(42), WireMessage.decode(byteArrayOf(42, 1, 2, 3)))
    }
}

class PeerSessionTest {
    private val alice = Identity.generate()
    private val bob = Identity.generate()
    private val pool = Executors.newCachedThreadPool()

    /** Two "phones" talking over a real local socket. */
    private fun connectPair(acceptAs: Identity = bob, expectFrom: Identity = alice): Pair<PeerSession, PeerSession> {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val accepted = pool.submit<PeerSession> {
            val s = server.accept()
            s.soTimeout = 5_000
            try {
                PeerSession.accept(s.getInputStream(), s.getOutputStream(), acceptAs.x25519Private, expectFrom.x25519Public)
            } catch (e: Exception) {
                s.close() // as the app does: a failed handshake closes the connection
                throw e
            }
        }
        val client = Socket(InetAddress.getLoopbackAddress(), server.localPort)
        client.soTimeout = 5_000
        val connected = PeerSession.connect(client.getInputStream(), client.getOutputStream(), alice.x25519Private, bob.x25519Public)
        return connected to accepted.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun exchangesMessagesBothWays() {
        val (a, b) = connectPair()
        val loc = WireMessage.Location(1, 1000, 51.5, -0.12, 10f, null, 80, "gps")
        a.send(loc)
        assertEquals(loc, b.receive())
        b.send(WireMessage.Ack(listOf(1)))
        assertEquals(WireMessage.Ack(listOf(1)), a.receive())
        repeat(200) { i -> a.send(WireMessage.Event(i.toLong(), i.toLong(), "test")) }
        repeat(200) { i -> assertEquals(WireMessage.Event(i.toLong(), i.toLong(), "test"), b.receive()) }
    }

    @Test
    fun refusesAPhoneThatIsntThePartner() {
        val stranger = Identity.generate()
        try {
            // Bob expects Alice, but the caller is using Alice's claimed identity without her key.
            connectPair(acceptAs = bob, expectFrom = stranger)
            fail("Connected to a stranger")
        } catch (e: Exception) {
            // expected: the handshake fails on one side or both
        }
    }
}

class TorLogRedactionTest {
    @Test
    fun shortensOnionAddressesAndRemovesIps() {
        val line = "Dec 20 21:30 [notice] Closing stream for 'duckduckgogg42xjoc72x3sjasowoarfbgcmvfimaftt6twagswzczad.onion': " +
            "hidden service is unavailable; relay 185.220.101.4:9001"
        val out = TorLink.redact(line)
        assertTrue(out.contains("duckdu…"))
        assertTrue(!out.contains("duckduckgogg42xjoc72"))
        assertTrue(out.contains("[ip]") && !out.contains("185.220"))
    }
}
