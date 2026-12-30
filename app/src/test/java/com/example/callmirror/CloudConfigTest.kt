package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudConfigTest {

    @Test
    fun normalizeHttpsBase_acceptsHttpsAndRejectsHttp() {
        assertEquals("https://ntfy.example.com", CloudConfig.normalizeHttpsBase("https://ntfy.example.com/"))
        assertNull(CloudConfig.normalizeHttpsBase("http://insecure.example.com"))
        assertNull(CloudConfig.normalizeHttpsBase(""))
        assertNull(CloudConfig.normalizeHttpsBase("not-a-url"))
    }

    @Test
    fun toWsBase_and_extractHost_workProperly() {
        assertEquals("wss://ntfy.example.com:8443", CloudConfig.toWsBase("https://ntfy.example.com:8443"))
        assertEquals("ntfy.example.com", CloudConfig.extractHost("https://ntfy.example.com:8443"))
    }
}
