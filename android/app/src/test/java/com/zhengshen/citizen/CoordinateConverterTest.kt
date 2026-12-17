package com.zhengshen.citizen

import com.zhengshen.citizen.core.geo.CoordinateConverter
import com.zhengshen.citizen.core.geo.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateConverterTest {
    @Test
    fun wgs84AndGcj02RoundTripWithinOneMeter() {
        val samples = listOf(
            GeoPoint(116.458210, 39.908742),
            GeoPoint(121.473701, 31.230416),
            GeoPoint(113.264385, 23.129112),
            GeoPoint(104.066541, 30.572269),
        )
        for (origin in samples) {
            val gcj = CoordinateConverter.wgs84ToGcj02(origin.lng, origin.lat)
            assertTrue(CoordinateConverter.haversineMeters(origin.lng, origin.lat, gcj.lng, gcj.lat) > 50.0)
            val back = CoordinateConverter.gcj02ToWgs84(gcj.lng, gcj.lat)
            val errMeters = CoordinateConverter.haversineMeters(origin.lng, origin.lat, back.lng, back.lat)
            assertTrue("round-trip error $errMeters exceeded 1m", errMeters < 1.0)
        }
    }

    @Test
    fun outOfChinaCoordinatesRemainUnchanged() {
        val gcj = CoordinateConverter.wgs84ToGcj02(-122.4194, 37.7749)
        assertEquals(-122.4194, gcj.lng, 1e-6)
        assertEquals(37.7749, gcj.lat, 1e-6)
    }

    @Test
    fun haversineDetectsR06DriftBoundary() {
        val p1 = GeoPoint(116.458210, 39.908742)
        val pNear = GeoPoint(116.458310, 39.908842)
        val pFar = GeoPoint(116.459210, 39.909442)
        val nearDrift = CoordinateConverter.maxPairwiseDriftMeters(listOf(p1, pNear))
        val farDrift = CoordinateConverter.maxPairwiseDriftMeters(listOf(p1, pFar))
        assertNotNull(nearDrift)
        assertNotNull(farDrift)
        assertTrue(nearDrift!! <= 50.0)
        assertTrue(farDrift!! > 50.0)
    }

    @Test
    fun rejectsZeroAndOutOfBoundsCoordinates() {
        assertFalse(CoordinateConverter.isValidWgs84(0.0, 0.0))
        assertFalse(CoordinateConverter.isValidWgs84(181.0, 39.0))
        assertFalse(CoordinateConverter.isValidWgs84(116.0, -95.0))
        assertTrue(CoordinateConverter.isValidWgs84(116.458210, 39.908742))
    }
}
