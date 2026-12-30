package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxLogicTest {

    @Test
    fun callPayload_preservesIdAndVersionThroughJson() {
        val payload = CallPayload(
            status = CallPayload.STATUS_RINGING,
            number = "+201000000000",
            name = "Test",
            callId = "call-42"
        )
        val parsed = CallPayload.fromJson(payload.toJson())
        assertNotNull(parsed)
        assertEquals(payload.id, parsed!!.id)
        assertEquals(CallPayload.PROTOCOL_VERSION, parsed.version)
        assertEquals("call-42", parsed.callId)
    }

    @Test
    fun computeNextRetryDelayMs_growsExponentiallyAndCapsAtOneHour() {
        assertEquals(15_000L, OutboxDb.computeNextRetryDelayMs(1))
        assertEquals(30_000L, OutboxDb.computeNextRetryDelayMs(2))
        assertEquals(60_000L, OutboxDb.computeNextRetryDelayMs(3))
        assertTrue(OutboxDb.computeNextRetryDelayMs(20) <= 60 * 60 * 1000L)
    }

    @Test
    fun parseTargetIps_splitsDistinctAndCapsAtFour() {
        val parsed = MessageDispatcher.parseTargetIps("192.168.1.2, 192.168.1.3; 192.168.1.2 192.168.1.4 192.168.1.5 192.168.1.6")
        assertEquals(listOf("192.168.1.2", "192.168.1.3", "192.168.1.4", "192.168.1.5"), parsed)
    }
}
