package app.homing.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TrackFilterTest {
    private val lat0 = 51.5
    private val lon0 = -0.12

    private fun fix(seconds: Long, northM: Double = 0.0, eastM: Double = 0.0, acc: Float = 10f, speed: Float? = null) = Fix(
        time = seconds * 1000,
        latitude = lat0 + northM / 111_320.0,
        longitude = lon0 + eastM / TrackFilter.metresPerDegreeLon(lat0),
        accuracyM = acc,
        speedMps = speed,
    )

    private fun metresFromOrigin(e: TrackFilter.Estimate) =
        LocationPolicy.distanceM(lat0, lon0, e.latitude, e.longitude)

    @Test
    fun rejectsAOneOffJump() {
        val f = TrackFilter()
        f.add(fix(0))
        f.add(fix(90))
        // 3 km away 90 seconds later: 33 m/s is possible, but 3 km in 10 seconds isn't.
        assertEquals(TrackFilter.Result.Rejected, f.add(fix(100, northM = 3_000.0)))
        val back = f.add(fix(190, northM = 5.0))
        assertTrue(back is TrackFilter.Result.Accepted)
    }

    @Test
    fun acceptsAJumpThatPersists() {
        val f = TrackFilter()
        f.add(fix(0))
        assertEquals(TrackFilter.Result.Rejected, f.add(fix(5, northM = 5_000.0)))
        assertEquals(TrackFilter.Result.Rejected, f.add(fix(6, northM = 5_000.0)))
        val third = f.add(fix(7, northM = 5_000.0))
        assertTrue(third is TrackFilter.Result.Accepted)
        assertTrue(metresFromOrigin((third as TrackFilter.Result.Accepted).estimate) > 4_900)
    }

    @Test
    fun acceptsAnyFixAfterALongGap() {
        val f = TrackFilter()
        f.add(fix(0))
        val later = f.add(fix(3_600, northM = 80_000.0))
        assertTrue(later is TrackFilter.Result.Accepted)
    }

    @Test
    fun smoothsJitterWhileStill() {
        val f = TrackFilter()
        val rnd = Random(42)
        var last: TrackFilter.Estimate? = null
        var rawErrors = 0.0
        for (i in 0 until 40) {
            val n = rnd.nextDouble(-25.0, 25.0)
            val e = rnd.nextDouble(-25.0, 25.0)
            rawErrors += kotlin.math.sqrt(n * n + e * e)
            last = (f.add(fix(i * 90L, n, e, acc = 20f, speed = 0f)) as TrackFilter.Result.Accepted).estimate
        }
        // Raw fixes average ~19 m off; the smoothed estimate should settle much closer.
        assertTrue(rawErrors / 40 > 12)
        assertTrue(metresFromOrigin(last!!) < 8)
    }

    @Test
    fun followsRealMovementClosely() {
        val f = TrackFilter()
        var e: TrackFilter.Estimate? = null
        // Walking north at 1.4 m/s with accurate fixes every 10 seconds.
        for (i in 0..30) {
            e = (f.add(fix(i * 10L, northM = i * 14.0, acc = 5f, speed = 1.4f)) as TrackFilter.Result.Accepted).estimate
        }
        assertTrue(kotlin.math.abs(metresFromOrigin(e!!) - 420) < 10)
    }
}
