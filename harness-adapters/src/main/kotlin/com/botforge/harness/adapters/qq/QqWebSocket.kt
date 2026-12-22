package com.botforge.harness.adapters.qq

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocketFactory

private const val WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
private const val OPCODE_CONTINUATION = 0x0
private const val OPCODE_TEXT = 0x1
private const val OPCODE_BINARY = 0x2
private const val OPCODE_CLOSE = 0x8
private const val OPCODE_PING = 0x9
private const val OPCODE_PONG = 0xA
private const val MAX_PAYLOAD = 64L * 1024 * 1024

private val RANDOM = SecureRandom()

internal object QqWebSocketHandshake {

    fun key(): String {
        val bytes = ByteArray(16)
        RANDOM.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun acceptFor(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        val hash = digest.digest((key + WEBSOCKET_GUID).toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(hash)
    }

    fun request(uri: URI, key: String): String {
        val host = uri.host ?: throw IOException("uri has no host")
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val query = uri.rawQuery
        val target = if (query.isNullOrEmpty()) path else "$path?$query"
        val hostHeader = if (uri.port > 0) "$host:${uri.port}" else host
        return buildString {
            append("GET ").append(target).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("User-Agent: botforge-harness\r\n")
            append("\r\n")
        }
    }
}

internal object QqWebSocketFrames {

    fun encodeText(text: String, mask: Boolean): ByteArray =
        frame(OPCODE_TEXT, text.toByteArray(Charsets.UTF_8), mask)

    fun encodeClose(code: Int, reason: String, mask: Boolean): ByteArray {
        val reasonBytes = reason.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(2 + reasonBytes.size)
        payload[0] = ((code shr 8) and 0xFF).toByte()
        payload[1] = (code and 0xFF).toByte()
        reasonBytes.copyInto(payload, 2)
        return frame(OPCODE_CLOSE, payload, mask)
    }

    fun encodePong(payload: ByteArray, mask: Boolean): ByteArray =
        frame(OPCODE_PONG, payload, mask)

    fun encodePing(payload: ByteArray, mask: Boolean): ByteArray =
        frame(OPCODE_PING, payload, mask)

    fun readMessage(
        input: InputStream,
        allowMasked: Boolean = false,
        onControl: (opcode: Int, payload: ByteArray) -> Unit,
    ): String? {
        val message = ByteArrayOutputStream()
        var fragmented = false
        while (true) {
            val first = input.read()
            if (first < 0) return null
            val fin = (first and 0x80) != 0
            if ((first and 0x70) != 0) throw IOException("reserved bits set")
            val opcode = first and 0x0F
            val second = input.read()
            if (second < 0) return null
            val masked = (second and 0x80) != 0
            if (masked && !allowMasked) throw IOException("masked server frame")
            val shortLength = second and 0x7F
            val length = when (shortLength) {
                126 -> readLength(input, 2)
                127 -> readLength(input, 8)
                else -> shortLength.toLong()
            }
            if (length < 0 || length > MAX_PAYLOAD) throw IOException("invalid payload length")
            val payload = ByteArray(length.toInt())
            if (masked) {
                val key = ByteArray(4)
                readFully(input, key)
                readFully(input, payload)
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor key[i % 4].toInt()).toByte()
                }
            } else {
                readFully(input, payload)
            }
            when (opcode) {
                OPCODE_CLOSE -> return null
                OPCODE_PING, OPCODE_PONG -> onControl(opcode, payload)
                OPCODE_CONTINUATION -> {
                    if (!fragmented) throw IOException("unexpected continuation frame")
                    message.write(payload)
                    if (fin) return message.toByteArray().toString(Charsets.UTF_8)
                }
                OPCODE_TEXT, OPCODE_BINARY -> {
                    if (fragmented) throw IOException("unexpected data frame")
                    if (fin) return payload.toString(Charsets.UTF_8)
                    fragmented = true
                    message.write(payload)
                }
                else -> throw IOException("unexpected opcode $opcode")
            }
        }
    }

    private fun frame(opcode: Int, payload: ByteArray, mask: Boolean): ByteArray {
        val lengthBytes = when {
            payload.size <= 125 -> 0
            payload.size <= 0xFFFF -> 2
            else -> 8
        }
        val maskBytes = if (mask) 4 else 0
        val out = ByteArray(2 + lengthBytes + maskBytes + payload.size)
        out[0] = (0x80 or opcode).toByte()
        var index = 2
        when (lengthBytes) {
            0 -> out[1] = payload.size.toByte()
            2 -> {
                out[1] = 126
                out[index++] = ((payload.size shr 8) and 0xFF).toByte()
                out[index++] = (payload.size and 0xFF).toByte()
            }
            else -> {
                out[1] = 127
                var shift = 56
                while (shift >= 0) {
                    out[index++] = ((payload.size.toLong() shr shift) and 0xFF).toByte()
                    shift -= 8
                }
            }
        }
        if (mask) {
            out[1] = (out[1].toInt() or 0x80).toByte()
            val key = ByteArray(4)
            RANDOM.nextBytes(key)
            key.copyInto(out, index)
            index += 4
            for (i in payload.indices) {
                out[index + i] = (payload[i].toInt() xor key[i % 4].toInt()).toByte()
            }
        } else {
            payload.copyInto(out, index)
        }
        return out
    }

    private fun readLength(input: InputStream, bytes: Int): Long {
        var value = 0L
        for (i in 0 until bytes) {
            val b = input.read()
            if (b < 0) throw IOException("unexpected end of stream")
            value = (value shl 8) or b.toLong()
        }
        return value
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var read = 0
        while (read < buffer.size) {
            val count = input.read(buffer, read, buffer.size - read)
            if (count < 0) throw IOException("unexpected end of stream")
            read += count
        }
    }
}

class QqWebSocketConnection private constructor(
    private val socket: Socket,
    private val input: InputStream,
    private val output: OutputStream,
) {

    private val closed = AtomicBoolean(false)

    fun sendText(text: String) {
        if (closed.get()) throw IOException("connection closed")
        output.write(QqWebSocketFrames.encodeText(text, true))
        output.flush()
    }

    fun readText(): String? {
        if (closed.get()) return null
        return QqWebSocketFrames.readMessage(input) { opcode, payload ->
            if (opcode == OPCODE_PING) {
                output.write(QqWebSocketFrames.encodePong(payload, true))
                output.flush()
            }
        }
    }

    fun close(code: Int = 1000, reason: String = "") {
        if (!closed.compareAndSet(false, true)) return
        runCatching {
            output.write(QqWebSocketFrames.encodeClose(code, reason, true))
            output.flush()
        }
        runCatching { socket.close() }
    }

    companion object {

        fun open(uri: URI, connectTimeoutMs: Int = 10_000, readTimeoutMs: Int = 0): QqWebSocketConnection {
            val host = uri.host ?: throw IOException("uri has no host")
            val secure = uri.scheme?.lowercase() == "wss"
            val port: Int = when {
                uri.port > 0 -> uri.port
                secure -> 443
                else -> 80
            }
            val raw = Socket()
            var socket: Socket = raw
            try {
                raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
                raw.soTimeout = readTimeoutMs
                if (secure) {
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    socket = factory.createSocket(raw, host, port, true)
                }
                val key = QqWebSocketHandshake.key()
                val output = socket.getOutputStream()
                output.write(QqWebSocketHandshake.request(uri, key).toByteArray(Charsets.UTF_8))
                output.flush()
                val input = socket.getInputStream()
                val statusLine = readLine(input) ?: throw IOException("empty handshake response")
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(input) ?: throw IOException("truncated handshake response")
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                }
                val status = statusLine.split(' ').getOrNull(1)
                if (status != "101") throw IOException("handshake rejected: $statusLine")
                if (headers["sec-websocket-accept"] != QqWebSocketHandshake.acceptFor(key)) {
                    throw IOException("handshake rejected: $statusLine")
                }
                return QqWebSocketConnection(socket, input, output)
            } catch (error: Exception) {
                runCatching { socket.close() }
                throw error
            }
        }

        private fun readLine(input: InputStream): String? {
            val buffer = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (buffer.size() == 0) null else buffer.toByteArray().toString(Charsets.UTF_8)
                if (b == '\n'.code) break
                if (b != '\r'.code) buffer.write(b)
            }
            return buffer.toByteArray().toString(Charsets.UTF_8)
        }
    }
}
