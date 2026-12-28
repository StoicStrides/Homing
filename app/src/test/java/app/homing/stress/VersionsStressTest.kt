package app.homing.stress

import app.homing.places.Circle
import app.homing.transport.WireMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two phones on different versions of Homing: every kind of message, both ways, against the real code of each past version. */
class VersionsStressTest {
    private val samples = listOf(
        WireMessage.Location(1, 1_000, 51.5, -0.1, 8f, null, 70, "gps"),
        WireMessage.Event(2, 2_000, "sos_start"),
        WireMessage.Ack(listOf(1, 2, 3)),
        WireMessage.Place(4, "p", "Home", 51.5, -0.1, 100, 3_000, false, listOf(Circle(51.6, -0.2, 50))),
        WireMessage.Picture(5, "avatar", 4_000, ByteArray(20) { 9 }),
        WireMessage.Item(6, "i", "Keys", "K", 1, "", Double.NaN, Double.NaN, true, false, 5_000, false),
        WireMessage.Correction(7, "c", 1, 2, "p", 6_000, false, false, 51.5, -0.1),
        WireMessage.ClosedRoad(8, "r", 51.5, -0.1, 7_000, false),
        WireMessage.AppVersions(listOf("app.homing" to 18L)),
        WireMessage.UpdateOffer("app.homing", 18, "0.13.1", 100, ByteArray(32), 3),
        WireMessage.UpdateAsk("app.homing", 18, 0, emptyList(), false),
    )

    @Test
    fun v02_understandsOrSkipsWhateverThisVersionSends() {
        val bad = samples.mapNotNull { m ->
            val name = m.javaClass.simpleName
            val read = runCatching { app.homing.stress.oldwire.v02.WireMessage.decode(m.encode()) }
            val got = read.getOrNull()?.javaClass?.simpleName
            val expected = if (name in setOf("Location", "Event", "Ack")) name else "Unknown"
            if (got == expected) null else "$name read as ${got ?: read.exceptionOrNull()}"
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    @Test
    fun v02_messagesAreUnderstoodHere() {
        val location = app.homing.stress.oldwire.v02.WireMessage.Location(1, 1_000, 51.5, -0.1, 8f, null, 70, "gps")
        assertEquals(samples[0], WireMessage.decode(location.encode()))
        val event = app.homing.stress.oldwire.v02.WireMessage.Event(2, 2_000, "sos_start")
        assertEquals(samples[1], WireMessage.decode(event.encode()))
    }

    @Test
    fun v04_understandsOrSkipsWhateverThisVersionSends() {
        val bad = samples.mapNotNull { m ->
            val name = m.javaClass.simpleName
            val read = runCatching { app.homing.stress.oldwire.v04.WireMessage.decode(m.encode()) }
            val got = read.getOrNull()?.javaClass?.simpleName
            val expected = if (name in setOf("Location", "Event", "Ack", "Place")) name else "Unknown"
            if (got == expected) null else "$name read as ${got ?: read.exceptionOrNull()}"
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    @Test
    fun v04_messagesAreUnderstoodHere() {
        val location = app.homing.stress.oldwire.v04.WireMessage.Location(1, 1_000, 51.5, -0.1, 8f, null, 70, "gps")
        assertEquals(samples[0], WireMessage.decode(location.encode()))
        val event = app.homing.stress.oldwire.v04.WireMessage.Event(2, 2_000, "sos_start")
        assertEquals(samples[1], WireMessage.decode(event.encode()))
        val place = app.homing.stress.oldwire.v04.WireMessage.Place(4, "p", "Home", 51.5, -0.1, 100, 3_000, false)
        assertEquals((samples[3] as WireMessage.Place).copy(extraAreas = emptyList()), WireMessage.decode(place.encode()))
    }

    @Test
    fun v05_understandsOrSkipsWhateverThisVersionSends() {
        val bad = samples.mapNotNull { m ->
            val name = m.javaClass.simpleName
            val read = runCatching { app.homing.stress.oldwire.v05.WireMessage.decode(m.encode()) }
            val got = read.getOrNull()?.javaClass?.simpleName
            val expected = if (name in setOf("Location", "Event", "Ack", "Place", "Picture", "Item")) name else "Unknown"
            if (got == expected) null else "$name read as ${got ?: read.exceptionOrNull()}"
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    @Test
    fun v05_messagesAreUnderstoodHere() {
        val location = app.homing.stress.oldwire.v05.WireMessage.Location(1, 1_000, 51.5, -0.1, 8f, null, 70, "gps")
        assertEquals(samples[0], WireMessage.decode(location.encode()))
        val event = app.homing.stress.oldwire.v05.WireMessage.Event(2, 2_000, "sos_start")
        assertEquals(samples[1], WireMessage.decode(event.encode()))
        val place = app.homing.stress.oldwire.v05.WireMessage.Place(4, "p", "Home", 51.5, -0.1, 100, 3_000, false)
        assertEquals((samples[3] as WireMessage.Place).copy(extraAreas = emptyList()), WireMessage.decode(place.encode()))
    }

    @Test
    fun v07_understandsOrSkipsWhateverThisVersionSends() {
        val bad = samples.mapNotNull { m ->
            val name = m.javaClass.simpleName
            val read = runCatching { app.homing.stress.oldwire.v07.WireMessage.decode(m.encode()) }
            val got = read.getOrNull()?.javaClass?.simpleName
            val expected = if (name in setOf("Location", "Event", "Ack", "Place", "Picture", "Item", "Correction")) name else "Unknown"
            if (got == expected) null else "$name read as ${got ?: read.exceptionOrNull()}"
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    @Test
    fun v07_messagesAreUnderstoodHere() {
        val location = app.homing.stress.oldwire.v07.WireMessage.Location(1, 1_000, 51.5, -0.1, 8f, null, 70, "gps")
        assertEquals(samples[0], WireMessage.decode(location.encode()))
        val event = app.homing.stress.oldwire.v07.WireMessage.Event(2, 2_000, "sos_start")
        assertEquals(samples[1], WireMessage.decode(event.encode()))
        val place = app.homing.stress.oldwire.v07.WireMessage.Place(4, "p", "Home", 51.5, -0.1, 100, 3_000, false)
        assertEquals((samples[3] as WireMessage.Place).copy(extraAreas = emptyList()), WireMessage.decode(place.encode()))
        val c = app.homing.stress.oldwire.v07.WireMessage.Correction(7, "c", 1, 2, "p", 6_000, false)
        assertEquals(WireMessage.Correction(7, "c", 1, 2, "p", 6_000, false), WireMessage.decode(c.encode()))
    }

    @Test
    fun v10_understandsOrSkipsWhateverThisVersionSends() {
        val bad = samples.mapNotNull { m ->
            val name = m.javaClass.simpleName
            val read = runCatching { app.homing.stress.oldwire.v10.WireMessage.decode(m.encode()) }
            val got = read.getOrNull()?.javaClass?.simpleName
            val expected = if (name in setOf("Location", "Event", "Ack", "Place", "Picture", "Item", "Correction")) name else "Unknown"
            if (got == expected) null else "$name read as ${got ?: read.exceptionOrNull()}"
        }
        assertTrue(bad.toString(), bad.isEmpty())
    }

    @Test
    fun v10_messagesAreUnderstoodHere() {
        val location = app.homing.stress.oldwire.v10.WireMessage.Location(1, 1_000, 51.5, -0.1, 8f, null, 70, "gps")
        assertEquals(samples[0], WireMessage.decode(location.encode()))
        val event = app.homing.stress.oldwire.v10.WireMessage.Event(2, 2_000, "sos_start")
        assertEquals(samples[1], WireMessage.decode(event.encode()))
        val place = app.homing.stress.oldwire.v10.WireMessage.Place(4, "p", "Home", 51.5, -0.1, 100, 3_000, false)
        assertEquals((samples[3] as WireMessage.Place).copy(extraAreas = emptyList()), WireMessage.decode(place.encode()))
    }
}
