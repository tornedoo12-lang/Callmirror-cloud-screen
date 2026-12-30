package com.example.callmirror

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLoggerTest {

    @Test
    fun sanitize_redactsNumbersCodesAndCiphertext() {
        val raw = "Call from +201012345678 code ABCD2-EFGH3-JKLM4-NPQR5 blob ENC2:abc123=="
        val clean = AppLogger.sanitize(raw)

        assertFalse(clean.contains("201012345678"))
        assertFalse(clean.contains("ABCD2-EFGH3"))
        assertFalse(clean.contains("abc123=="))
        assertTrue(clean.contains("[redacted-number]"))
        assertTrue(clean.contains("[redacted-code]"))
        assertTrue(clean.contains("ENC2:[redacted]"))
    }
}
