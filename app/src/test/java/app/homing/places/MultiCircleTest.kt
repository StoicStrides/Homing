package app.homing.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MultiCircleTest {
    // An L-shaped place: a house circle and a garden circle 150 m east.
    private val lat = 51.5
    private val lon = -0.12
    private val eastDeg = 150 / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)))
    private val home = Zone("home", "Home", listOf(Circle(lat, lon, 60), Circle(lat, lon + eastDeg, 100)))

    private fun fixEast(metres: Double) = Fix(0, lat, lon + metres / (111_320.0 * kotlin.math.cos(Math.toRadians(lat))), 10f)

    @Test
    fun insideAnyCircleIsInsideThePlace() {
        assertEquals("home", GeoFence.step(null, fixEast(0.0), listOf(home)))
        assertEquals("home", GeoFence.step(null, fixEast(200.0), listOf(home)))
        // The gap between the circles' edges is under the leaving margin, so walking across it isn't leaving.
        assertEquals("home", GeoFence.step("home", fixEast(55.0), listOf(home)))
        assertNull(GeoFence.step("home", fixEast(400.0), listOf(home)))
    }

    @Test
    fun circlesSurviveStorage() {
        val circles = listOf(Circle(51.5, -0.12, 60), Circle(51.501, -0.118, 120))
        assertEquals(circles, Circle.decode(Circle.encode(circles)))
        assertEquals(emptyList<Circle>(), Circle.decode(""))
        assertEquals(emptyList<Circle>(), Circle.decode("nonsense;1,2"))
    }
}
