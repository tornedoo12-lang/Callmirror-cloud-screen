package com.example.callmirror

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PqKeyExchangeTest {

    private val pairingCode = "ABCD2-EFGH3-JKLM4-NPQR5"

    @Test
    fun hybridExchange_derivesMatchingSessionKeyAndEncryptsRoundTrip() {
        val t0 = System.nanoTime()
        val responder = PqKeyExchange.generateKeyPair()
        val init = PqKeyExchange.initiate(responder.mlkemPublic, responder.x25519Public, pairingCode)
        val responderKey = PqKeyExchange.complete(
            responder,
            init.mlkemCiphertext,
            init.initiatorX25519Public,
            pairingCode
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        println("Hybrid ML-KEM-768 + X25519 exchange took %.2f ms (pub=%dB, ct=%dB)".format(
            elapsedMs, responder.mlkemPublic.size, init.mlkemCiphertext.size
        ))

        assertEquals(32, init.sessionKey.size)
        assertArrayEquals(init.sessionKey, responderKey)

        val message = "secret callmirror pq payload".toByteArray(Charsets.UTF_8)
        val enc = PqKeyExchange.encryptWithSessionKey(message, init.sessionKey, aadVersion = 2)
        val dec = PqKeyExchange.decryptWithSessionKey(enc, responderKey, aadVersion = 2)
        assertNotNull(dec)
        assertArrayEquals(message, dec)

        // Version-bound AAD must reject mismatched version
        assertNull(PqKeyExchange.decryptWithSessionKey(enc, responderKey, aadVersion = 3))
    }

    @Test
    fun hybridExchange_rejectsTamperedCiphertextOrWrongPairingCode() {
        val responder = PqKeyExchange.generateKeyPair()
        val init = PqKeyExchange.initiate(responder.mlkemPublic, responder.x25519Public, pairingCode)

        val tamperedCt = init.mlkemCiphertext.copyOf()
        tamperedCt[0] = (tamperedCt[0].toInt() xor 0xFF).toByte()
        val tamperedKey = PqKeyExchange.complete(responder, tamperedCt, init.initiatorX25519Public, pairingCode)
        assertFalse(init.sessionKey.contentEquals(tamperedKey))

        val wrongCodeKey = PqKeyExchange.complete(
            responder,
            init.mlkemCiphertext,
            init.initiatorX25519Public,
            "WXYZ9-UVWX8-RSTU7-MNOP6"
        )
        assertFalse(init.sessionKey.contentEquals(wrongCodeKey))
    }
}
