package com.botforge.harness.adapters.qq

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QqWebSocketTest {

    @Test
    fun acceptForKeyMatchesRfcExample() {
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            QqWebSocketHandshake.acceptFor("dGhlIHNhbXBsZSBub25jZQ=="),
        )
    }

    @Test
    fun handshakeRequestHasRequiredHeaders() {
        val request = QqWebSocketHandshake.request(
            URI("wss://api.sgroup.qq.com/websocket/?x=1"),
            "dGhlIHNhbXBsZSBub25jZQ==",
        )
        assertTrue(request.startsWith("GET /websocket/?x=1 HTTP/1.1\r\n"))
        assertTrue(request.contains("Host: api.sgroup.qq.com"))
        assertTrue(request.contains("Upgrade: websocket"))
        assertTrue(request.contains("Connection: Upgrade"))
        assertTrue(request.contains("Sec-WebSocket-Version: 13"))
        assertTrue(request.endsWith("\r\n\r\n"))
    }

    @Test
    fun textFrameRoundTrip() {
        val short = "abcde"
        assertEquals(short, decode(QqWebSocketFrames.encodeText(short, true)))
        val medium = "x".repeat(200)
        assertEquals(medium, decode(QqWebSocketFrames.encodeText(medium, true)))
        val large = "y".repeat(70_000)
        assertEquals(large, decode(QqWebSocketFrames.encodeText(large, true)))
    }

    @Test
    fun maskedServerFrameIsRejected() {
        val frame = rawFrame(opcode = 0x1, payload = "hi".toByteArray(), fin = true, mask = true)
        assertFailsWith<IOException> {
            QqWebSocketFrames.readMessage(ByteArrayInputStream(frame)) { _, _ -> }
        }
    }

    @Test
    fun pingIsReportedToTheCallback() {
        val pingPayload = "beat".toByteArray()
        val bytes = ByteArrayOutputStream().apply {
            write(rawFrame(opcode = 0x9, payload = pingPayload, fin = true, mask = false))
            write(QqWebSocketFrames.encodeText("after", false))
        }.toByteArray()
        val controls = mutableListOf<Pair<Int, ByteArray>>()
        val text = QqWebSocketFrames.readMessage(ByteArrayInputStream(bytes)) { opcode, payload ->
            controls.add(opcode to payload)
        }
        assertEquals("after", text)
        assertEquals(1, controls.size)
        assertEquals(9, controls.single().first)
        assertTrue(pingPayload.contentEquals(controls.single().second))
    }

    @Test
    fun closeFrameReturnsNull() {
        val frame = QqWebSocketFrames.encodeClose(1000, "bye", false)
        assertNull(decode(frame))
    }

    @Test
    fun fragmentedMessageIsAssembled() {
        val bytes = ByteArrayOutputStream().apply {
            write(rawFrame(opcode = 0x1, payload = "hel".toByteArray(), fin = false, mask = false))
            write(rawFrame(opcode = 0x0, payload = "lo".toByteArray(), fin = true, mask = false))
        }.toByteArray()
        assertEquals("hello", decode(bytes))
    }

    private fun decode(bytes: ByteArray): String? =
        QqWebSocketFrames.readMessage(ByteArrayInputStream(bytes), allowMasked = true) { _, _ -> }

    private fun rawFrame(opcode: Int, payload: ByteArray, fin: Boolean, mask: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (fin) 0x80 else 0x00) or opcode)
        val maskBit = if (mask) 0x80 else 0x00
        when {
            payload.size <= 125 -> out.write(maskBit or payload.size)
            payload.size <= 0xFFFF -> {
                out.write(maskBit or 126)
                out.write((payload.size shr 8) and 0xFF)
                out.write(payload.size and 0xFF)
            }
            else -> {
                out.write(maskBit or 127)
                var shift = 56
                while (shift >= 0) {
                    out.write(((payload.size.toLong() shr shift) and 0xFF).toInt())
                    shift -= 8
                }
            }
        }
        if (mask) {
            val key = intArrayOf(0x37, 0xFA, 0x21, 0x3D)
            key.forEach { out.write(it) }
            payload.forEachIndexed { index, byte ->
                out.write((byte.toInt() xor key[index % 4]) and 0xFF)
            }
        } else {
            out.write(payload)
        }
        return out.toByteArray()
    }
}
