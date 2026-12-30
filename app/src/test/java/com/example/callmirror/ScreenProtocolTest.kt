package com.example.callmirror

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class ScreenProtocolTest {

    private val code = "ABCD2-EFGH3-JKLM4-NPQR5"

    @Test
    fun encodeDecodeFrame_roundTripSucceeds() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 0xFF.toByte(), 0xD9.toByte())
        val enc = ScreenProtocol.encodeFrame(seq = 1, jpeg = jpeg, code = code)
        assertNotNull(enc)

        val frame = ScreenProtocol.decodeFrame(enc!!, code, lastSeq = 0)
        assertNotNull(frame)
        assertEquals(1, frame!!.seq)
        assertArrayEquals(jpeg, frame.jpeg)
    }

    @Test
    fun decodeFrame_rejectsOutOfOrderSeq() {
        val jpeg = byteArrayOf(1, 2, 3)
        val enc = ScreenProtocol.encodeFrame(seq = 5, jpeg = jpeg, code = code)!!
        assertNull(ScreenProtocol.decodeFrame(enc, code, lastSeq = 5))
        assertNull(ScreenProtocol.decodeFrame(enc, code, lastSeq = 6))
    }

    @Test
    fun readFrame_rejectsTooShortLength() {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).writeInt(20)
        val input = DataInputStream(ByteArrayInputStream(baos.toByteArray()))
        assertNull(ScreenProtocol.readFrame(input, code, lastSeq = 0))
    }

    @Test
    fun readFrame_rejectsOversizedFrame() {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).writeInt(4 * 1024 * 1024)
        val input = DataInputStream(ByteArrayInputStream(baos.toByteArray()))
        assertNull(ScreenProtocol.readFrame(input, code, lastSeq = 0))
    }
}
