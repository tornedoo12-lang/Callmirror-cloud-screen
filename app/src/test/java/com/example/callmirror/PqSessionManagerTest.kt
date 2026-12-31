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
            val payload = """{"status":"ping","id":"abc123"}"""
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
}
