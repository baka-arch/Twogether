package app.twogether.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceTest {
    private val delhi = Place(28.6129, 77.2295, 12f, 1_800_000_000_000)
    private val agra = Place(27.1751, 78.0421, 20f, 1_800_000_000_000)

    @Test
    fun `a place survives the trip`() {
        assertEquals(delhi, Place.fromBytes(delhi.toBytes()))
    }

    @Test
    fun `every place takes the same number of bytes`() {
        assertEquals(Place(0.0, 0.0, 0f, 0).toBytes().size, delhi.toBytes().size)
    }

    @Test
    fun `nonsense is refused`() {
        listOf(
            delhi.copy(latitude = 91.0),
            delhi.copy(longitude = -181.0),
            delhi.copy(latitude = Double.NaN),
            delhi.copy(accuracyMeters = Float.POSITIVE_INFINITY),
        ).forEach { bad ->
            assertThrows(IllegalArgumentException::class.java) { Place.fromBytes(bad.toBytes()) }
        }
        assertThrows(IllegalArgumentException::class.java) { Place.fromBytes(ByteArray(3)) }
        assertThrows(IllegalArgumentException::class.java) {
            Place.fromBytes(delhi.toBytes().also { it[0] = 9 })
        }
    }

    @Test
    fun `distance is right`() {
        assertEquals(178_500.0, delhi.distanceTo(agra), 1_500.0)
        assertEquals(0.0, delhi.distanceTo(delhi), 0.001)
        // Either side of the date line is close, not a world apart.
        assertTrue(Place(0.0, 179.999, 1f, 0).distanceTo(Place(0.0, -179.999, 1f, 0)) < 300)
    }

    @Test
    fun `distances read well`() {
        assertEquals("40 m", Place.formatDistance(42.0))
        assertEquals("1.0 km", Place.formatDistance(996.0))
        assertEquals("3.2 km", Place.formatDistance(3_210.0))
        assertEquals("10 km", Place.formatDistance(9_960.0))
        assertEquals("Right by each other", Place.describeApart(delhi, delhi))
    }

    @Test
    fun `an old location put back later still counts as old`() {
        val signed = 1_000_000L
        val replayedAt = signed + 3 * Place.VISIBLE_FOR_MS
        val shown = Place.trustedTime(signed, replayedAt)
        assertEquals(signed, shown)
        assertFalse(Place.isVisible(shown, replayedAt))
    }

    @Test
    fun `a sender clock running ahead cannot make a location last longer`() {
        val server = 1_000_000L
        assertEquals(server, Place.trustedTime(server + 999_999, server))
    }

    @Test
    fun `visible for a day`() {
        assertTrue(Place.isVisible(0, Place.VISIBLE_FOR_MS - 1))
        assertFalse(Place.isVisible(0, Place.VISIBLE_FOR_MS))
    }
}
