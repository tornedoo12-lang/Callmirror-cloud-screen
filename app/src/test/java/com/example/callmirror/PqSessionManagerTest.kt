package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PqSessionManagerTest {

    private val code = "ABCD-EFGH-1234"

    @Test
    fun `encryptEnvelope uses PQ1 prefix when session key is active and decrypts cleanly`() {
        val kp = PqKeyExchange.generateKeyPair()
        val encap = PqKeyExchange.initiate(kp.mlkemPublic, kp.x25519Public, code)
        val responderKey = PqKeyExchange.complete(kp, encap.mlkemCiphertext, encap.initiatorX25519Public, code)
        assertTrue(encap.sessionKey.contentEquals(responderKey))

        PqSessionManager.setSessionKeyForTest(encap.sessionKey)
        try {
            val now = System.currentTimeMillis()
            val payload = """{"status":"ping","id":"abc123","timestamp":$now,"sentAt":$now}"""
            val wire = PqSessionManager.encryptEnvelope(payload, code)
            assertNotNull(wire)
            assertTrue(wire!!.startsWith(PqSessionManager.PQ_PREFIX))

            PqSessionManager.setSessionKeyForTest(responderKey)
            val plain = PqSessionManager.decryptEnvelope(wire, code)
            assertEquals(payload, plain)
        } finally {
            PqSessionManager.setSessionKeyForTest(null)
        }
    }

    @Test
    fun `legacy fallback works when no PQ session is active`() {
        PqSessionManager.setSessionKeyForTest(null)
        val payload = """{"status":"ringing","id":"xyz789","timestamp":${System.currentTimeMillis()}}"""
        val wire = PqSessionManager.encryptEnvelope(payload, code)
        assertNotNull(wire)
        assertTrue(!wire!!.startsWith(PqSessionManager.PQ_PREFIX))
        assertEquals(payload, PqSessionManager.decryptEnvelope(wire, code))
    }

    @Test
    fun `PQ1 ciphertext cannot be decrypted without matching session key`() {
        val kp = PqKeyExchange.generateKeyPair()
        val encap = PqKeyExchange.initiate(kp.mlkemPublic, kp.x25519Public, code)
        PqSessionManager.setSessionKeyForTest(encap.sessionKey)
        try {
            val wire = PqSessionManager.encryptEnvelope("secret", code)!!
            PqSessionManager.setSessionKeyForTest(null)
            assertNull(PqSessionManager.decryptEnvelope(wire, code))
        } finally {
            PqSessionManager.setSessionKeyForTest(null)
        }
    }

    @Test
    fun `strict mode blocks silent downgrade and rejects non-handshake legacy ciphertext`() {
        PqSessionManager.setSessionKeyForTest(null)
        PqSessionManager.setStrictModeForTest(true)
        try {
            val now = System.currentTimeMillis()
            val normal = """{"status":"chat","text":"hi","timestamp":$now,"sentAt":$now}"""
            val handshake = """{"status":"pq_hello","text":"abc","timestamp":$now,"sentAt":$now}"""

            assertNull(PqSessionManager.encryptEnvelope(normal, code, forceLegacy = false))
            val legacyWire = CryptoUtils.encrypt(normal, code)!!
            assertNull(PqSessionManager.decryptEnvelope(legacyWire, code))

            val hsWire = PqSessionManager.encryptEnvelope(handshake, code, forceLegacy = true)!!
            assertNotNull(PqSessionManager.decryptEnvelope(hsWire, code))
        } finally {
            PqSessionManager.clearSession(null)
        }
    }

    @Test
    fun `binary screen frame uses PQ envelope and rejects legacy in strict mode`() {
        val kp = PqKeyExchange.generateKeyPair()
        val encap = PqKeyExchange.initiate(kp.mlkemPublic, kp.x25519Public, code)
        val responderKey = PqKeyExchange.complete(kp, encap.mlkemCiphertext, encap.initiatorX25519Public, code)
        PqSessionManager.setSessionKeyForTest(encap.sessionKey)
        PqSessionManager.setStrictModeForTest(true)
        try {
            val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 0xFF.toByte(), 0xD9.toByte())
            val pqFrame = ScreenProtocol.encodeFrame(1, fakeJpeg, code)
            assertNotNull(pqFrame)
            PqSessionManager.setSessionKeyForTest(responderKey)
            val decoded = ScreenProtocol.decodeFrame(pqFrame!!, code, 0)
            assertNotNull(decoded)
            assertEquals(1, decoded!!.seq)
            assertTrue(fakeJpeg.contentEquals(decoded.jpeg))

            // Legacy frame must be rejected under strict PQ mode
            val legacyFrame = CryptoUtils.encryptBytes(ByteArray(20), code)!!
            assertNull(ScreenProtocol.decodeFrame(legacyFrame, code, 0))
        } finally {
            PqSessionManager.clearSession(null)
        }
    }

    @Test
    fun `PQ1 decryptEnvelope checks sentAt freshness and allows 30m old event with fresh sentAt`() {
        val kp = PqKeyExchange.generateKeyPair()
        val encap = PqKeyExchange.initiate(kp.mlkemPublic, kp.x25519Public, code)
        PqSessionManager.setSessionKeyForTest(encap.sessionKey)
        try {
            val now = 1_700_000_000_000L
            val staleSentAt = now - (15 * 60 * 1000L)
            val staleJson = """{"status":"chat","text":"old","timestamp":$staleSentAt,"sentAt":$staleSentAt}"""
            val staleWire = PqSessionManager.encryptEnvelope(staleJson, code)!!
            assertNull(PqSessionManager.decryptEnvelope(staleWire, code, nowMs = now))

            val thirtyMinAgo = now - (30 * 60 * 1000L)
            val delayedJson = """{"status":"ringing","id":"pqdelay1","timestamp":$thirtyMinAgo,"sentAt":$now}"""
            val delayedWire = PqSessionManager.encryptEnvelope(delayedJson, code)!!
            val out = PqSessionManager.decryptEnvelope(delayedWire, code, nowMs = now)
            assertNotNull(out)
            assertTrue(out!!.contains("pqdelay1"))
        } finally {
            PqSessionManager.clearSession(null)
        }
    }
}
