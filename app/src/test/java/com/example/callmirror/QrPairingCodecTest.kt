package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QrPairingCodecTest {

    private val code = "ABCD2-EFGH3-JKLM4-NPQR5"

    @Test
    fun encodeDecode_roundTripSucceeds() {
        val now = 1_700_000_000_000L
        val uri = QrPairingCodec.encode(code = code, ip = "192.168.1.55", port = 8080, nowMs = now)
        val parsed = QrPairingCodec.decode(uri, nowMs = now + 60_000L)

        assertNotNull(parsed)
        assertEquals(code, parsed!!.code)
        assertEquals("192.168.1.55", parsed.ip)
        assertEquals(8080, parsed.port)
        assertEquals(6, parsed.shortConfirmCode().length)
    }

    @Test
    fun decode_rejectsExpiredQr() {
        val now = 1_700_000_000_000L
        val uri = QrPairingCodec.encode(code = code, ip = null, nowMs = now, ttlMs = 10_000L)
        assertNull(QrPairingCodec.decode(uri, nowMs = now + 10_001L))
    }

    @Test
    fun decode_rejectsInvalidSchemeOrWeakCode() {
        assertNull(QrPairingCodec.decode("https://example.com/pair?code=$code&exp=9999999999999"))
        assertNull(QrPairingCodec.decode("callmirror://pair?code=000000000000&exp=9999999999999"))
    }

    @Test
    fun decode_rejectsConsumedNonceAndBindsPeerKey() {
        QrPairingCodec.clearConsumedForTest()
        val now = 1_700_000_000_000L
        val uri = QrPairingCodec.encode(code = code, ip = null, nowMs = now, nonce = "nonce123456")
        val first = QrPairingCodec.decode(uri, nowMs = now + 1000L)
        assertNotNull(first)
        val boundA = first!!.shortConfirmCode("peerA")
        val boundB = first.shortConfirmCode("peerB")
        org.junit.Assert.assertNotEquals(boundA, boundB)

        QrPairingCodec.markConsumed(first.nonce)
        assertNull(QrPairingCodec.decode(uri, nowMs = now + 2000L))
        QrPairingCodec.clearConsumedForTest()
    }

    @Test
    fun decode_rejectsPersistedConsumedNonce() {
        val backingStore = mutableSetOf<String>()
        QrPairingCodec.clearConsumedForTest()
        QrPairingCodec.configureNoncePersistence(
            load = { backingStore.toSet() },
            save = { backingStore.add(it) }
        )
        val now = 1_700_000_000_000L
        val uri = QrPairingCodec.encode(code = code, ip = null, nowMs = now, nonce = "persist999")
        assertNotNull(QrPairingCodec.decode(uri, nowMs = now + 500L))
        QrPairingCodec.markConsumed("persist999")
        // Simulate process restart: clear in-memory cache while disk store keeps nonce
        QrPairingCodec.clearConsumedForTest()
        QrPairingCodec.configureNoncePersistence(
            load = { backingStore.toSet() },
            save = { backingStore.add(it) }
        )
        assertNull(QrPairingCodec.decode(uri, nowMs = now + 1000L))
        QrPairingCodec.clearConsumedForTest()
    }

    @Test
    fun encodeDecode_keyTagProducesIdenticalConfirmCodeOnBothScreens() {
        QrPairingCodec.clearConsumedForTest()
        val now = 1_700_000_000_000L
        val uri = QrPairingCodec.encode(
            code = code,
            ip = "192.168.1.10",
            port = 8080,
            nowMs = now,
            nonce = "tagnonce1",
            keyTag = "A1B2C3D4"
        )
        val senderParsed = QrPairingCodec.decode(uri, nowMs = now + 100L)!!
        val receiverParsed = QrPairingCodec.decode(uri, nowMs = now + 2000L)!!
        assertEquals("A1B2C3D4", receiverParsed.keyTag)
        assertEquals(
            senderParsed.shortConfirmCode(senderParsed.keyTag),
            receiverParsed.shortConfirmCode(receiverParsed.keyTag)
        )
        QrPairingCodec.clearConsumedForTest()
    }

    @Test
    fun verifyAndConsume_rejectsMismatchWithoutConsumingAndAcceptsMatchOnce() {
        QrPairingCodec.clearConsumedForTest()
        val now = 1_700_000_000_000L
        val uri = QrPairingCodec.encode(
            code = code,
            ip = "192.168.1.10",
            port = 8080,
            nowMs = now,
            nonce = "gateNonce1",
            keyTag = "DEADBEEF"
        )
        val parsed = QrPairingCodec.decode(uri, nowMs = now + 500L)!!
        val expected = parsed.shortConfirmCode(parsed.keyTag)
        var acceptedCount = 0

        // Mismatch must reject, NOT invoke callback, and NOT consume nonce
        val badResult = QrPairingCodec.verifyAndConsume(parsed, "000000") { acceptedCount++ }
        org.junit.Assert.assertFalse(badResult)
        assertEquals(0, acceptedCount)
        org.junit.Assert.assertFalse(QrPairingCodec.isConsumed("gateNonce1"))

        // Matching code must accept once and consume nonce
        val okResult = QrPairingCodec.verifyAndConsume(parsed, expected.lowercase()) { acceptedCount++ }
        org.junit.Assert.assertTrue(okResult)
        assertEquals(1, acceptedCount)
        org.junit.Assert.assertTrue(QrPairingCodec.isConsumed("gateNonce1"))

        // Replay attempt with same nonce must fail
        val replayResult = QrPairingCodec.verifyAndConsume(parsed, expected) { acceptedCount++ }
        org.junit.Assert.assertFalse(replayResult)
        assertEquals(1, acceptedCount)
        QrPairingCodec.clearConsumedForTest()
    }

    @Test
    fun verifyAndConsume_exceptionInOnAcceptDoesNotConsumeNonceAndAllowsRetry() {
        QrPairingCodec.clearConsumedForTest()
        val now = 1_700_000_000_000L
        val uri = QrPairingCodec.encode(
            code = code,
            ip = "192.168.1.10",
            port = 8080,
            nowMs = now,
            nonce = "retryNonce1",
            keyTag = "CAFEBABE"
        )
        val parsed = QrPairingCodec.decode(uri, nowMs = now + 200L)!!
        val expected = parsed.shortConfirmCode(parsed.keyTag)

        // First attempt throws inside onAccept -> nonce MUST NOT be consumed
        var threw = false
        try {
            QrPairingCodec.verifyAndConsume(parsed, expected) {
                throw IllegalStateException("Simulated keystore write failure")
            }
        } catch (_: IllegalStateException) {
            threw = true
        }
        org.junit.Assert.assertTrue(threw)
        org.junit.Assert.assertFalse(QrPairingCodec.isConsumed("retryNonce1"))

        // Second attempt succeeds -> nonce is now consumed once
        var savedCount = 0
        val retryOk = QrPairingCodec.verifyAndConsume(parsed, expected) { savedCount++ }
        org.junit.Assert.assertTrue(retryOk)
        assertEquals(1, savedCount)
        org.junit.Assert.assertTrue(QrPairingCodec.isConsumed("retryNonce1"))

        // Third attempt (replay) must fail
        val replay = QrPairingCodec.verifyAndConsume(parsed, expected) { savedCount++ }
        org.junit.Assert.assertFalse(replay)
        assertEquals(1, savedCount)
        QrPairingCodec.clearConsumedForTest()
    }
}
