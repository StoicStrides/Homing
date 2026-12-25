package app.homing.stress

import app.homing.transport.WireMessage
import app.homing.updates.Incoming
import app.homing.updates.UpdateEngine
import app.homing.updates.UpdateHost
import app.homing.updates.UpdateSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/** Passing updates between the phones when things go wrong. */
class UpdateStressTest {
    private val root = File(System.getProperty("java.io.tmpdir"), "update-stress-${System.nanoTime()}").also { it.mkdirs() }
    private var time = 1_000_000L

    @After fun tidy() { root.deleteRecursively() }

    private inner class Phone(val name: String) : UpdateHost {
        override val dir = File(root, "$name-updates")
        val apps = HashMap<String, UpdateSource>()
        val ready = ArrayList<Incoming>()
        val jobs = ArrayDeque<() -> Unit>()
        var chunkBytes = 0L
        lateinit var engine: UpdateEngine
        override fun installed() = apps.mapValues { it.value.version }
        override fun installedFile(app: String) = apps[app]?.file
        override fun source(app: String) = apps[app]
        override fun unmetered() = true
        override fun busy() = false
        override fun check(app: String, version: Long, file: File): String? = null
        override fun onReady(update: Incoming) { ready += update }
        fun start() = apply { engine = UpdateEngine(this, { time }) { jobs += it } }
        fun has(app: String, version: Long, bytes: ByteArray) = apply {
            apps[app] = UpdateSource(version, "0.$version", File(root, "$name-$app-$version").also { it.writeBytes(bytes) })
        }

        fun link(other: Phone, change: (WireMessage) -> WireMessage? = { it }) = engine.onConnected { m ->
            if (m is WireMessage.UpdateChunk) chunkBytes += m.data.size
            change(m)?.let { other.engine.onMessage(WireMessage.decode(it.encode())) }
        }
    }

    /** Like the real queue, a job that fails doesn't stop the ones after it. */
    private fun work(vararg phones: Phone, until: () -> Boolean = { false }) {
        var steps = 0
        while (phones.any { it.jobs.isNotEmpty() } && !until()) {
            phones.forEach { p -> p.jobs.removeFirstOrNull()?.let { runCatching(it) } }
            check(steps++ < 100_000) { "Never settles" }
        }
    }

    private val old = ByteArray(1_000_000).also { Random(1).nextBytes(it) }
    private val new = ByteArray(1_200_000).also { Random(2).nextBytes(it) }
    private val newer = ByteArray(1_300_000).also { Random(3).nextBytes(it) }

    /** Storage fails while an update is arriving; the phones stay connected for six hours. */
    @Test
    fun b8_aFailingDiskDoesntFetchTheSameUpdateForever() {
        val liv = Phone("liv").has("app.homing", 1, old).start()
        val toby = Phone("toby").has("app.homing", 2, new).start()
        var broken = false
        toby.link(liv) { m ->
            if (m is WireMessage.UpdateChunk && !broken) {
                broken = true
                liv.dir.listFiles()!!.filter { it.name.endsWith(".part") }.forEach { it.delete(); it.mkdir() }
            }
            m
        }
        liv.link(toby)
        work(liv, toby)
        repeat(6 * 60) { time += 60_001; liv.engine.tick(); toby.engine.tick(); work(liv, toby) }
        val times = toby.chunkBytes / new.size.toDouble()
        assertTrue("Sent %.0f times over in six hours; shown as %s".format(times, liv.engine.state.value.incoming.map { it.stage }), times < 3)
    }

    /** An update is ready with its notification showing, then the other phone gets a newer one still. */
    @Test
    fun b10_theReadyNotificationStillWorksWhenANewerVersionIsOffered() {
        val liv = Phone("liv").has("app.homing", 1, old).start()
        val toby = Phone("toby").has("app.homing", 2, new).start()
        toby.link(liv); liv.link(toby); work(liv, toby)
        val file = liv.ready.single().file!!
        assertTrue(file.exists())
        toby.has("app.homing", 3, newer)
        toby.engine.tick()
        work(liv, toby) { liv.engine.state.value.incoming.any { it.version == 3L } }
        assertTrue("The file behind \"ready, tap to install\" is deleted before the newer one has arrived", file.exists())
    }

    /** One piece arrives damaged, once. */
    @Test
    fun b17_oneDamagedTransferIsTriedAgain() {
        val liv = Phone("liv").has("app.homing", 1, old).start()
        val toby = Phone("toby").has("app.homing", 2, new).start()
        var damaged = false
        val change = { m: WireMessage ->
            if (m is WireMessage.UpdateChunk && !damaged) { damaged = true; WireMessage.UpdateChunk(m.app, m.version, m.index, m.data.copyOf().also { it[0] = (it[0] + 1).toByte() }) } else m
        }
        toby.link(liv, change); liv.link(toby); work(liv, toby)
        repeat(5) { time += 60_001; liv.engine.tick(); toby.engine.tick(); work(liv, toby) }
        assertEquals("Never fetched again until Homing restarts", 1, liv.ready.size)
    }

    /** Every piece arrives damaged, until Try again is pressed. */
    @Test
    fun b17b_itGivesUpInTheEndAndTryAgainWorks() {
        val liv = Phone("liv").has("app.homing", 1, old).start()
        val toby = Phone("toby").has("app.homing", 2, new).start()
        var damaging = true
        toby.link(liv) { m -> if (m is WireMessage.UpdateChunk && damaging) WireMessage.UpdateChunk(m.app, m.version, m.index, ByteArray(m.data.size)) else m }
        liv.link(toby); work(liv, toby)
        repeat(60) { time += 60_001; liv.engine.tick(); toby.engine.tick(); work(liv, toby) }
        assertEquals(Incoming.Stage.FAILED, liv.engine.state.value.incoming.single().stage)
        assertTrue(toby.chunkBytes < new.size)
        damaging = false
        liv.engine.getNow("app.homing"); work(liv, toby)
        assertTrue(liv.ready.single().file!!.readBytes().contentEquals(new))
    }

    /** The older one that was ready is installed while a newer one is still arriving. */
    @Test
    fun b10b_anInstalledUpdateIsClearedAway() {
        val liv = Phone("liv").has("app.homing", 1, old).start()
        val toby = Phone("toby").has("app.homing", 2, new).start()
        toby.link(liv); liv.link(toby); work(liv, toby)
        val second = liv.ready.single().file!!
        toby.has("app.homing", 3, newer); toby.engine.tick()
        work(liv, toby) { liv.engine.state.value.incoming.any { it.version == 3L } }
        liv.has("app.homing", 2, new); liv.engine.tick(); work(liv, toby)
        assertTrue(!second.exists())
        assertEquals(3L, liv.ready.last().version)
        assertEquals(listOf(liv.ready.last().file), liv.dir.listFiles()!!.toList())
    }

    /** Killed half way, then restarted: carries on and ends with the right file. */
    @Test
    fun aHalfFetchedUpdateCarriesOnAfterARestart() {
        val liv = Phone("liv").has("app.homing", 1, old).start()
        val toby = Phone("toby").has("app.homing", 2, new).start()
        toby.link(liv); liv.link(toby)
        work(liv, toby) { liv.engine.state.value.incoming.firstOrNull()?.let { it.got > new.size / 2 } == true }
        liv.jobs.clear(); toby.jobs.clear()
        assertTrue(liv.ready.isEmpty())
        val before = toby.chunkBytes
        liv.start(); toby.link(liv); liv.link(toby); work(liv, toby)
        assertTrue(liv.ready.single().file!!.readBytes().contentEquals(new))
        assertTrue("Fetched ${toby.chunkBytes - before} again", toby.chunkBytes - before < new.size * 0.6)
    }

    /** The half-fetched file is changed on disk while Homing is stopped. */
    @Test
    fun aChangedHalfFetchedFileIsNoticed() {
        val liv = Phone("liv").has("app.homing", 1, old).start()
        val toby = Phone("toby").has("app.homing", 2, new).start()
        toby.link(liv); liv.link(toby)
        work(liv, toby) { liv.engine.state.value.incoming.firstOrNull()?.let { it.got > new.size / 2 } == true }
        liv.jobs.clear(); toby.jobs.clear()
        liv.dir.listFiles()!!.single().let { f -> f.writeBytes(f.readBytes().also { b -> for (i in b.indices step 1000) b[i] = 1 }) }
        liv.start(); toby.link(liv); liv.link(toby); work(liv, toby)
        liv.ready.forEach { assertTrue("A changed file was offered for install", it.file!!.readBytes().contentEquals(new)) }
        assertEquals(1, liv.ready.size)
    }

    /** A phone with an older version never pulls the newer phone back. */
    @Test
    fun anOlderVersionIsNeverOfferedOrTaken() {
        val liv = Phone("liv").has("app.homing", 5, old).start()
        val toby = Phone("toby").has("app.homing", 2, new).start()
        toby.link(liv); liv.link(toby); work(liv, toby)
        assertTrue(toby.ready.single().version == 5L && liv.ready.isEmpty())
        liv.engine.onMessage(WireMessage.UpdateOffer("app.homing", 2, "0.2", 100, ByteArray(32), 1)); work(liv, toby)
        assertNull(liv.engine.state.value.incoming.firstOrNull())
    }
}
