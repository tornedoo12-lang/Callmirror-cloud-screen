package com.example.callmirror

import android.util.Log
import java.io.InputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Encrypted + authenticated local (Wi-Fi / Hotspot) transport with explicit ACK.
 * Receiver replies `ACK <id>\n` only after decrypting and validating the payload.
 */
object SecureTransport {

    private const val TAG = "SecureTransport"
    private const val MAX_LINE = 16 * 1024
    private const val READ_TIMEOUT_MS = 5000
    private const val ACK_TIMEOUT_MS = 2000

    /**
     * Sends one encrypted line and waits up to 2s for `ACK <payload.id>`.
     * Returns true only when the receiver explicitly acknowledges receipt.
     */
    fun send(ip: String, port: Int, payload: CallPayload, code: String, connectTimeoutMs: Int = 2500): Boolean {
        if (!CryptoUtils.isStrongCode(code)) {
            Log.w(TAG, "Not sending: pairing code missing or too short")
            return false
        }
        val freshPayload = payload.copy(sentAt = System.currentTimeMillis())
        val isHandshake = freshPayload.status == CallPayload.STATUS_PQ_HELLO || freshPayload.status == CallPayload.STATUS_PQ_INIT
        val encrypted = PqSessionManager.encryptEnvelope(freshPayload.toJson(), code, forceLegacy = isHandshake) ?: return false
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.connect(InetSocketAddress(ip, port), connectTimeoutMs)
            socket.soTimeout = ACK_TIMEOUT_MS
            val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), "UTF-8"), true)
            writer.println(encrypted)
            writer.flush()

            val ackLine = readBoundedLine(socket.getInputStream())?.trim()
            val expected = "ACK ${payload.id}"
            if (ackLine == expected) {
                true
            } else {
                Log.w(TAG, "Missing or invalid ACK (got: ${ackLine ?: "eof"})")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Local send failed")
            false
        } finally {
            try { socket?.close() } catch (ignored: Exception) {}
        }
    }

    /**
     * Reads one bounded line from the socket, decrypts & validates it,
     * sends `ACK <id>\n` on success, and returns the payload (or null if invalid).
     */
    fun receive(socket: Socket, code: String): CallPayload? {
        if (!CryptoUtils.isStrongCode(code)) return null
        return try {
            socket.soTimeout = READ_TIMEOUT_MS
            val line = readBoundedLine(socket.getInputStream()) ?: return null
            val plain = PqSessionManager.decryptEnvelope(line.trim(), code) ?: return null
            val payload = CallPayload.fromJson(plain) ?: return null
            try {
                val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), "UTF-8"), true)
                writer.println("ACK ${payload.id}")
                writer.flush()
            } catch (_: Exception) {
                // Non-fatal if sender disconnected early
            }
            payload
        } catch (e: Exception) {
            null
        }
    }

    private fun readBoundedLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < MAX_LINE) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) break
            sb.append(b.toChar())
        }
        return if (sb.isEmpty() || sb.length >= MAX_LINE) null else sb.toString()
    }
}
