package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class RemoteControlTest {

    @Test
    fun requestLocationCommand_roundTrips() {
        val p = CallPayload(status = CallPayload.STATUS_CMD_REQUEST_LOCATION)
        val parsed = CallPayload.fromJson(p.toJson())
        assertNotNull(parsed)
        assertEquals(CallPayload.STATUS_CMD_REQUEST_LOCATION, parsed!!.status)
    }

    @Test
    fun setGpsTrackingCommand_roundTripsOnOffState() {
        val on = CallPayload(status = CallPayload.STATUS_CMD_SET_GPS_TRACKING, text = "on")
        val off = CallPayload(status = CallPayload.STATUS_CMD_SET_GPS_TRACKING, text = "off")
        assertEquals("on", CallPayload.fromJson(on.toJson())?.text)
        assertEquals("off", CallPayload.fromJson(off.toJson())?.text)
    }
}
