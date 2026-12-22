package org.meshtop.android.ui.screens

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class MapNodeDistanceTest {
    private val receiver = RoutePoint("a".repeat(64), 10.0, 20.0)

    @Test fun coincidentAndNearbyCoordinates() {
        assertEquals(0.0, mapNodeDistanceMeters(receiver, 10.0, 20.0)!!, 0.001)
        assertEquals(111_195.08, mapNodeDistanceMeters(receiver, 11.0, 20.0)!!, 1.0)
        assertEquals(111.195, mapNodeDistanceMeters(receiver, 10.001, 20.0)!!, 0.1)
    }

    @Test fun shortestDistanceAcrossDatelineAndAntipodes() {
        val dateline = RoutePoint(receiver.key, 10.0, 179.9)
        assertEquals(21_901.15, mapNodeDistanceMeters(dateline, 10.0, -179.9)!!, 5.0)
        assertEquals(20_015_114.44, mapNodeDistanceMeters(receiver, -10.0, -160.0)!!, 5.0)
    }

    @Test fun unavailableOrInvalidPosition() {
        assertNull(mapNodeDistanceMeters(null, 10.0, 20.0))
        assertNull(mapNodeDistanceMeters(receiver.copy(latitude = 91.0), 10.0, 20.0))
        assertNull(mapNodeDistanceMeters(receiver.copy(latitude = 0.0, longitude = 0.0), 10.0, 20.0))
        assertNull(mapNodeDistanceMeters(receiver, 0.0, 0.0))
        assertNull(mapNodeDistanceMeters(receiver, Double.NaN, 20.0))
        assertNull(mapNodeDistanceMeters(receiver, 10.0, 181.0))
    }

    @Test fun readableMetricUnits() {
        assertEquals("0 m", formatMapNodeDistance(0.0, Locale.US))
        assertEquals("125 m", formatMapNodeDistance(124.8, Locale.US))
        assertEquals("1.00 km", formatMapNodeDistance(1000.0, Locale.US))
        assertEquals("12.35 km", formatMapNodeDistance(12345.6, Locale.US))
        assertEquals("12,35 km", formatMapNodeDistance(12345.6, Locale.GERMANY))
    }
}
