package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAndLocationTest {

    @Test
    fun chatPayload_roundTripsCorrectly() {
        val payload = CallPayload(status = CallPayload.STATUS_CHAT, text = "Hello paired device")
        val parsed = CallPayload.fromJson(payload.toJson())
        assertNotNull(parsed)
        assertEquals(CallPayload.STATUS_CHAT, parsed!!.status)
        assertEquals("Hello paired device", parsed.text)
    }

    @Test
    fun locationPayload_roundTripsCoordinates() {
        val payload = CallPayload(
            status = CallPayload.STATUS_LOCATION,
            lat = 24.7136,
            lon = 46.6753,
            text = "Current location"
        )
        val parsed = CallPayload.fromJson(payload.toJson())
        assertNotNull(parsed)
        assertEquals(CallPayload.STATUS_LOCATION, parsed!!.status)
        assertEquals(24.7136, parsed.lat!!, 0.0001)
        assertEquals(46.6753, parsed.lon!!, 0.0001)
    }

    @Test
    fun locationHelper_validatesAndFormatsGeoUri() {
        assertTrue(LocationHelper.isValidCoordinate(24.7136, 46.6753))
        assertFalse(LocationHelper.isValidCoordinate(0.0, 0.0))
        assertFalse(LocationHelper.isValidCoordinate(95.0, 10.0))
        assertTrue(LocationHelper.formatGeoUri(24.7136, 46.6753).startsWith("geo:24.713600,46.675300"))
    }
}
