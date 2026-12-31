package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CryptoUtilsTest {

    private val validCode = "ABCD2-EFGH3-JKLM4-NPQR5"

    @Before
    fun setUp() {
        CryptoUtils.clearReplayCacheForTesting()
    }

    @Test
    fun isStrongCode_rejectsWeakAndShortCodes() {
        assertFalse(CryptoUtils.isStrongCode(""))
        assertFalse(CryptoUtils.isStrongCode("short123"))
        assertFalse(CryptoUtils.isStrongCode("000000000000"))
        assertFalse(CryptoUtils.isStrongCode("abababababab"))
        assertTrue(CryptoUtils.isStrongCode(validCode))
        assertTrue(CryptoUtils.isStrongCode(CryptoUtils.generateStrongCode()))
    }

    @Test
    fun encryptDecrypt_roundTripSucceeds() {
        val payload = CallPayload(
            status = CallPayload.STATUS_RINGING,
            number = "+201000000000",
            name = "Test Caller",
            callId = "c1"
        ).toJson()

        val encrypted = CryptoUtils.encrypt(payload, validCode)
        assertNotNull(encrypted)
        assertTrue(encrypted!!.startsWith("ENC2:"))

        val decrypted = CryptoUtils.decrypt(encrypted, validCode)
        assertEquals(payload, decrypted)
    }

    @Test
    fun decrypt_rejectsUnencryptedMessage() {
        val plain = CallPayload(status = CallPayload.STATUS_PING).toJson()
        assertNull(CryptoUtils.decrypt(plain, validCode))
    }

    @Test
    fun decrypt_rejectsWrongKey() {
        val payload = CallPayload(status = CallPayload.STATUS_PING).toJson()
        val encrypted = CryptoUtils.encrypt(payload, validCode)!!
        assertNull(CryptoUtils.decrypt(encrypted, "WXYZ9-UVWX8-RSTU7-MNOP6"))
    }

    @Test
    fun decrypt_rejectsTamperedCiphertext() {
        val payload = CallPayload(status = CallPayload.STATUS_PING).toJson()
        val encrypted = CryptoUtils.encrypt(payload, validCode)!!
        val lastChar = encrypted.last()
        val flipped = if (lastChar == 'A') 'B' else 'A'
        val tampered = encrypted.dropLast(1) + flipped
        assertNull(CryptoUtils.decrypt(tampered, validCode))
    }

    @Test
    fun decrypt_rejectsStaleMessage() {
        val staleTs = System.currentTimeMillis() - (15 * 60 * 1000L)
        val payload = CallPayload(status = CallPayload.STATUS_PING, timestamp = staleTs).toJson()
        val encrypted = CryptoUtils.encrypt(payload, validCode)!!
        assertNull(CryptoUtils.decrypt(encrypted, validCode))
    }

    @Test
    fun decrypt_acceptsDelayedEventWithFreshSentAt() {
        val now = System.currentTimeMillis()
        val eventTs = now - (30 * 60 * 1000L) // 30 minutes ago (Receiver was offline)
        val original = CallPayload(status = CallPayload.STATUS_RINGING, id = "delayed001", timestamp = eventTs, sentAt = now)
        val encrypted = CryptoUtils.encrypt(original.toJson(), validCode)!!
        val decrypted = CryptoUtils.decrypt(encrypted, validCode)
        assertNotNull(decrypted)
        val parsed = CallPayload.fromJson(decrypted!!)!!
        assertEquals("delayed001", parsed.id)
        assertEquals(eventTs, parsed.timestamp)
        assertEquals(now, parsed.sentAt)
    }

    @Test
    fun decrypt_rejectsReplayedMessage() {
        val payload = CallPayload(status = CallPayload.STATUS_PING).toJson()
        val encrypted = CryptoUtils.encrypt(payload, validCode)!!
        assertNotNull(CryptoUtils.decrypt(encrypted, validCode))
        assertNull(CryptoUtils.decrypt(encrypted, validCode))
    }

    @Test
    fun topicFor_and_screenTopicFor_areDistinctAndDoNotLeakCode() {
        val topic = CryptoUtils.topicFor(validCode)
        val screenTopic = CryptoUtils.screenTopicFor(validCode)
        assertNotEquals(topic, screenTopic)
        assertFalse(topic.contains("abcd2", ignoreCase = true))
        assertFalse(screenTopic.contains("abcd2", ignoreCase = true))
    }

    @Test
    fun generateSalt_returns32HexCharsAndVaries() {
        val s1 = CryptoUtils.generateSalt()
        val s2 = CryptoUtils.generateSalt()
        assertEquals(32, s1.length)
        assertNotEquals(s1, s2)
    }

    @Test
    fun handshake_verifiesMatchingKeyAndRejectsWrongKeyOrSalt() {
        val salt = CryptoUtils.generateSalt()
        val nonce = "nonce-12345"
        val proof = CryptoUtils.createHandshake(validCode, nonce, salt)
        assertTrue(CryptoUtils.verifyHandshake(validCode, nonce, proof, salt))
        assertFalse(CryptoUtils.verifyHandshake("WXYZ9-UVWX8-RSTU7-MNOP6", nonce, proof, salt))
        assertFalse(CryptoUtils.verifyHandshake(validCode, "other-nonce", proof, salt))
        assertFalse(CryptoUtils.verifyHandshake(validCode, nonce, proof, CryptoUtils.generateSalt()))
    }
}
