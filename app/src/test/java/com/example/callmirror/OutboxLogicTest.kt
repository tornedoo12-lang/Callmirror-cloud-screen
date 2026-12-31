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

    @Test
    fun retryScheduling_cloudAcceptSchedulesLocalBackoffAndStopsAtMaxAttempts() {
        // Cloud accepted, local ACK missing -> stays STATE_ACCEPTED_CLOUD and schedules backoff retry
        val first = OutboxDb.nextOutcomeAfterAttempt(deliveredLocal = false, acceptedCloud = true, attemptsSoFar = 0)
        assertEquals(OutboxDb.STATE_ACCEPTED_CLOUD, first.state)
        assertEquals(1, first.attempts)
        assertEquals(15_000L, first.nextDelayMs)
        assertEquals(15_000L, MessageDispatcher.nextRetryDelayToSchedule(deliveredLocal = false, nextDelayMs = first.nextDelayMs))

        // Second attempt grows backoff to 30s
        val second = OutboxDb.nextOutcomeAfterAttempt(deliveredLocal = false, acceptedCloud = true, attemptsSoFar = 1)
        assertEquals(30_000L, second.nextDelayMs)

        // Local ACK arrives -> terminates immediately, no further retry
        val delivered = OutboxDb.nextOutcomeAfterAttempt(deliveredLocal = true, acceptedCloud = true, attemptsSoFar = 1)
        assertEquals(OutboxDb.STATE_DELIVERED_LOCAL, delivered.state)
        org.junit.Assert.assertNull(delivered.nextDelayMs)
        org.junit.Assert.assertNull(MessageDispatcher.nextRetryDelayToSchedule(deliveredLocal = true, nextDelayMs = 30_000L))

        // Reaches MAX_ATTEMPTS -> transitions to STATE_FAILED with no retry (no infinite loop)
        val failed = OutboxDb.nextOutcomeAfterAttempt(deliveredLocal = false, acceptedCloud = true, attemptsSoFar = OutboxDb.MAX_ATTEMPTS - 1)
        assertEquals(OutboxDb.STATE_FAILED, failed.state)
        assertEquals(OutboxDb.MAX_ATTEMPTS, failed.attempts)
        org.junit.Assert.assertNull(failed.nextDelayMs)
    }

    @Test
    fun recordDeliveryResult_usesProductionPathForAllStatesAndBackoff() {
        val baseTime = 1_700_000_000_000L

        // 1) Cloud accepted, local ACK missing -> STATE_ACCEPTED_CLOUD, backoff 15s
        val first = OutboxDb.buildDeliveryResultFields(deliveredLocal = false, acceptedCloud = true, attemptsSoFar = 0, nowMs = baseTime)
        assertEquals(OutboxDb.STATE_ACCEPTED_CLOUD, first["state"])
        assertEquals(1, first["attempts"])
        assertEquals(1, first["accepted_cloud"])
        assertEquals("awaiting_local_ack", first["last_error"])
        assertEquals(baseTime + 15_000L, first["next_at"])

        // 2) Second cloud-only attempt -> backoff grows to 30s
        val second = OutboxDb.buildDeliveryResultFields(deliveredLocal = false, acceptedCloud = true, attemptsSoFar = 1, nowMs = baseTime)
        assertEquals(OutboxDb.STATE_ACCEPTED_CLOUD, second["state"])
        assertEquals(2, second["attempts"])
        assertEquals(baseTime + 30_000L, second["next_at"])

        // 3) Local ACK arrives -> STATE_DELIVERED_LOCAL with no next_at scheduled
        val delivered = OutboxDb.buildDeliveryResultFields(deliveredLocal = true, acceptedCloud = true, attemptsSoFar = 2, nowMs = baseTime)
        assertEquals(OutboxDb.STATE_DELIVERED_LOCAL, delivered["state"])
        assertEquals(1, delivered["delivered_local"])
        org.junit.Assert.assertNull(delivered["next_at"])
        org.junit.Assert.assertNull(delivered["last_error"])

        // 4) Reaches MAX_ATTEMPTS without local ACK -> STATE_FAILED with no next_at scheduled
        val failed = OutboxDb.buildDeliveryResultFields(deliveredLocal = false, acceptedCloud = true, attemptsSoFar = OutboxDb.MAX_ATTEMPTS - 1, nowMs = baseTime)
        assertEquals(OutboxDb.STATE_FAILED, failed["state"])
        assertEquals(OutboxDb.MAX_ATTEMPTS, failed["attempts"])
        org.junit.Assert.assertNull(failed["next_at"])
    }
}
