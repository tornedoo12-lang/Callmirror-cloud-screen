package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsGatewayTest {

    @Test
    fun `validates phone numbers properly`() {
        assertTrue(SmsGateway.isValidPhoneNumber("+966501234567"))
        assertTrue(SmsGateway.isValidPhoneNumber("050 123-4567"))
        assertFalse(SmsGateway.isValidPhoneNumber(""))
        assertFalse(SmsGateway.isValidPhoneNumber("12"))
        assertFalse(SmsGateway.isValidPhoneNumber("abc-defg"))
    }

    @Test
    fun `truncates long sms bodies`() {
        val longBody = "a".repeat(1500)
        assertEquals(SmsGateway.MAX_BODY_LEN, SmsGateway.truncateBody(longBody).length)
    }
}
