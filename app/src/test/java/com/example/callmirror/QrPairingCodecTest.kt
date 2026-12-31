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
}
