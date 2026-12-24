package app.homing.updates

import app.homing.transport.WireMessage
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

class UpdateEngineTest {
    private val root = File(System.getProperty("java.io.tmpdir"), "updates-test-${System.nanoTime()}").also { it.mkdirs() }
    private var time = 1_000_000L

    @After fun tidy() { root.deleteRecursively() }

    private inner class Phone(val name: String) : UpdateHost {
        override val dir = File(root, "$name-updates")
        val apps = HashMap<String, UpdateSource>()
        var wifi = true
        var urgent = false
        var refuse: String? = null
        val ready = ArrayList<Incoming>()
        val jobs = ArrayDeque<() -> Unit>()
        val sent = ArrayList<WireMessage>()
        lateinit var engine: UpdateEngine
        override fun installed() = apps.mapValues { it.value.version }
        override fun installedFile(app: String) = apps[app]?.file
        override fun source(app: String) = apps[app]
        override fun unmetered() = wifi
        override fun busy() = urgent
        override fun check(app: String, version: Long, file: File) = refuse
        override fun onReady(update: Incoming) { ready += update }
        fun start() = apply { engine = UpdateEngine(this, { time }) { jobs += it } }
        fun has(app: String, version: Long, bytes: ByteArray) = apply {
            apps[app] = UpdateSource(version, "0.$version", File(root, "$name-$app-$version").also { it.writeBytes(bytes) })
        }
    }

    /** Runs both phones until neither has anything left to do, passing messages through their real encoding. */
    private fun settle(a: Phone, b: Phone, drop: (WireMessage) -> Boolean = { false }) {
        a.link(b, drop)
        b.link(a, drop)
        work(a, b)
    }

    private fun work(vararg phones: Phone) {
        var steps = 0
        while (phones.any { it.jobs.isNotEmpty() }) {
            phones.forEach { p -> p.jobs.removeFirstOrNull()?.invoke() }
            check(steps++ < 100_000) { "Never settles" }
        }
    }

    private fun Phone.link(other: Phone, drop: (WireMessage) -> Boolean) {
        engine.onConnected { m ->
            sent += m
            if (!drop(m)) other.engine.onMessage(WireMessage.decode(m.encode()))
        }
    }

    private val old = ByteArray(1_500_000).also { Random(1).nextBytes(it) }

    /** The old file with some bytes added near the start and a stretch changed, as a new build would have. */
    private val new = old.copyOfRange(0, 300_000) + ByteArray(1234) { 7 } + old.copyOfRange(300_000, 900_000) +
        ByteArray(60_000).also { Random(2).nextBytes(it) } + old.copyOfRange(960_000, old.size)

    @Test
    fun piecesCoverTheFileAndLineUpAgainAfterAChange() {
        val a = File(root, "a").also { it.writeBytes(old) }
        val b = File(root, "b").also { it.writeBytes(new) }
        val first = ArrayList<Chunk>()
        var end = 0L
        Chunks.scan(a) { offset, c -> assertEquals(end, offset); end += c.length; first += c }
        assertEquals(old.size.toLong(), end)
        val known = first.map { it.hash.toList() }.toSet()
        var fresh = 0L
        val sha = Chunks.scan(b) { _, c -> if (c.hash.toList() !in known) fresh += c.length }
        assertArrayEquals(Chunks.sha256(b), sha)
        assertTrue("$fresh bytes differ", fresh < 350_000)
    }

    @Test
    fun theNewerVersionReachesTheOtherPhoneSendingOnlyWhatChanged() {
        val toby = Phone("toby").has("app.homing", 2, new).start()
        val liv = Phone("liv").has("app.homing", 1, old).start()
        settle(toby, liv)
        val got = liv.ready.single()
        assertEquals(2L, got.version)
        assertArrayEquals(new, got.file!!.readBytes())
        val bytes = toby.sent.filterIsInstance<WireMessage.UpdateChunk>().sumOf { it.data.size }
        assertTrue("$bytes sent", bytes < 350_000)
        assertTrue(toby.ready.isEmpty())
        assertEquals("app.homing", toby.engine.state.value.outgoing.single().app)
        // Installed: nothing left to offer, and the file is tidied away.
        liv.has("app.homing", 2, new)
        liv.engine.tick()
        work(toby, liv)
        assertTrue(toby.engine.state.value.outgoing.isEmpty())
        assertTrue(liv.engine.state.value.incoming.isEmpty())
        assertTrue(liv.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun onlyAppsTheOtherPhoneHasAreOffered() {
        val toby = Phone("toby").has("app.homing", 2, new).has("app.filex", 9, old).start()
        val liv = Phone("liv").has("app.homing", 2, new).start()
        settle(toby, liv)
        assertTrue(toby.sent.none { it is WireMessage.UpdateOffer })
        assertTrue(liv.engine.state.value.incoming.isEmpty())
    }

    @Test
    fun aDroppedConnectionCarriesOnWhereItStopped() {
        val toby = Phone("toby").has("app.homing", 2, ByteArray(3_000_000).also { Random(5).nextBytes(it) }).start()
        val liv = Phone("liv").has("app.homing", 1, old).start()
        var passed = 0
        settle(toby, liv) { m -> m is WireMessage.UpdateChunk && ++passed > 20 }
        assertTrue(liv.ready.isEmpty())
        // Homing restarts on Liv's phone too, so only the part file is left.
        liv.jobs.clear()
        liv.start()
        toby.sent.clear()
        settle(toby, liv)
        assertEquals(2L, liv.ready.single().version)
        val again = toby.sent.count { it is WireMessage.UpdateChunk }
        val all = ArrayList<Chunk>().also { l -> Chunks.scan(toby.apps.getValue("app.homing").file) { _, c -> l += c } }.size
        assertEquals(all - 20, again)
    }

    @Test
    fun waitsForWifiUnlessToldNotTo() {
        val toby = Phone("toby").has("app.homing", 2, new).start()
        val liv = Phone("liv").has("app.homing", 1, old).start()
        liv.wifi = false
        toby.wifi = false
        settle(toby, liv)
        assertEquals(Incoming.Stage.NEEDS_WIFI, liv.engine.state.value.incoming.single().stage)
        assertTrue(toby.sent.none { it is WireMessage.UpdateChunk })
        liv.engine.getNow("app.homing")
        work(toby, liv)
        assertEquals(Incoming.Stage.READY, liv.engine.state.value.incoming.single().stage)
    }

    @Test
    fun givesWayToAnSosThenCarriesOn() {
        val toby = Phone("toby").has("app.homing", 2, new).start()
        val liv = Phone("liv").has("app.homing", 1, old).start()
        toby.urgent = true
        settle(toby, liv)
        assertTrue(toby.sent.none { it is WireMessage.UpdateList || it is WireMessage.UpdateChunk })
        toby.urgent = false
        time += 61_000
        liv.engine.tick()
        work(toby, liv)
        assertEquals(1, liv.ready.size)
    }

    @Test
    fun aFileThatFailsItsChecksIsNeverReadyOrFetchedAgain() {
        val toby = Phone("toby").has("app.homing", 2, new).start()
        val liv = Phone("liv").has("app.homing", 1, old).start()
        liv.refuse = "Signed with a different key"
        settle(toby, liv)
        assertTrue(liv.ready.isEmpty())
        val shown = liv.engine.state.value.incoming.single()
        assertEquals(Incoming.Stage.FAILED, shown.stage)
        assertNull(shown.file)
        assertTrue(liv.dir.listFiles()!!.isEmpty())
        toby.sent.clear()
        settle(toby, liv)
        assertTrue(toby.sent.none { it is WireMessage.UpdateChunk })
    }

    @Test
    fun olderOrOversizedOffersAreIgnored() {
        val liv = Phone("liv").has("app.homing", 5, old).start()
        val asks = ArrayList<WireMessage>()
        liv.engine.onConnected { asks += it }
        liv.engine.onMessage(WireMessage.UpdateOffer("app.homing", 5, "x", 100, ByteArray(32), 1))
        liv.engine.onMessage(WireMessage.UpdateOffer("app.homing", 9, "x", Long.MAX_VALUE, ByteArray(32), 1))
        liv.engine.onMessage(WireMessage.UpdateOffer("com.other", 9, "x", 100, ByteArray(32), 1))
        work(liv)
        assertTrue(asks.none { it is WireMessage.UpdateAsk })
    }

    @Test
    fun piecesSurviveBeingCompressedAndCantGrowPastTheirLimit() {
        fun trip(data: ByteArray) = (WireMessage.decode(WireMessage.UpdateChunk("app.homing", 3, 7, data).encode()) as WireMessage.UpdateChunk).data
        val text = ByteArray(Chunks.MAX) { (it % 50).toByte() }
        val noise = ByteArray(Chunks.MAX).also { Random(9).nextBytes(it) }
        assertArrayEquals(text, trip(text))
        assertArrayEquals(noise, trip(noise))
        assertTrue(WireMessage.UpdateChunk("app.homing", 3, 7, text).encode().size < 5_000)
        assertTrue(WireMessage.UpdateChunk("app.homing", 3, 7, noise).encode().size < 60_000)
        val huge = java.io.ByteArrayOutputStream().also { o ->
            java.util.zip.DeflaterOutputStream(o, java.util.zip.Deflater(9, true)).use { it.write(ByteArray(5_000_000)) }
        }.toByteArray()
        assertEquals(Chunks.MAX, Chunks.unpack(huge).size)
    }

    @Test
    fun versionNamesCantReachOutsideTheFolder() {
        assertEquals("evil", UpdateEngine.clean("../../~evil").trim('.'))
        assertEquals("0.13.0", UpdateEngine.clean("0.13.0"))
        assertEquals("new", UpdateEngine.clean("~/~"))
    }
}
