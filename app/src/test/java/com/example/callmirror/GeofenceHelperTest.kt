package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeofenceHelperTest {

    @Test
    fun `haversine distance is accurate within tolerance`() {
        // Riyadh rough center to ~1.11km north
        val d = GeofenceHelper.distanceMeters(24.7136, 46.6753, 24.7236, 46.6753)
        assertTrue("Expected ~1112m, got $d", d in 1050.0..1180.0)
    }

    @Test
    fun `detects enter and exit transitions accurately`() {
        val cfg = GeofenceHelper.GeofenceConfig(enabled = true, centerLat = 24.7136, centerLon = 46.6753, radiusMeters = 300.0)
        val (initInside, initTrans) = GeofenceHelper.detectTransition(null, 24.7136, 46.6753, cfg)
        assertTrue(initInside)
        assertEquals(GeofenceHelper.Transition.NONE, initTrans)

        val (outInside, exitTrans) = GeofenceHelper.detectTransition(true, 24.7236, 46.6753, cfg)
        assertFalse(outInside)
        assertEquals(GeofenceHelper.Transition.EXIT, exitTrans)

        val (inInside, enterTrans) = GeofenceHelper.detectTransition(false, 24.7137, 46.6753, cfg)
        assertTrue(inInside)
        assertEquals(GeofenceHelper.Transition.ENTER, enterTrans)
    }
}
