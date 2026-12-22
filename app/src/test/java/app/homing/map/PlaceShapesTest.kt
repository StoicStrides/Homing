package app.homing.map

import app.homing.places.Circle
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceShapesTest {
    @Test
    fun overlappingCirclesBecomeOneOutline() {
        val shape = PlaceShapes.outlineRings(listOf(Circle(51.5, -0.12, 100), Circle(51.5, -0.1185, 100)))
        assertEquals(1, shape.size)
        assertEquals(1, shape[0].size) // one outer ring, no holes
    }

    @Test
    fun separateCirclesStaySeparate() {
        val shape = PlaceShapes.outlineRings(listOf(Circle(51.5, -0.12, 50), Circle(51.51, -0.12, 50)))
        assertEquals(2, shape.size)
    }
}
