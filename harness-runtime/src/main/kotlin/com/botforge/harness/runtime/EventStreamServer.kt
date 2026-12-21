package com.botforge.harness.runtime

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val EVENT_STREAM_SERVER_GET: String = "GET"
private const val EVENT_STREAM_SERVER_ROUTE_PREFIX: String = "/events/sessions"
private const val EVENT_STREAM_SERVER_LAST_EVENT_ID: String = "last-event-id"
private const val EVENT_STREAM_SERVER_RUN_ID_KEY: String = "run_id"
private const val EVENT_STREAM_SERVER_REQUEST_TIMEOUT_MS: Int = 10_000
private const val EVENT_STREAM_SERVER_SCHEME: String = "http" + "://"

class SocketEventStreamChannel(private val socket: Socket) : EventStreamChannel {

    private var writer: BufferedWriter? = null

    private fun outputWriter(): BufferedWriter {
        val existing = writer
        if (existing != null) return existing
        val created = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
        writer = created
        return created
    }

    override suspend fun sendText(text: String) {
        val target = outputWriter()
        target.write(text)
        target.flush()
    }

    override suspend fun close() {
        try {
            socket.close()
        } catch (ignored: IOException) {
        }
    }
}

class EventStreamServer(
    private val service: EventStreamService,
    private val bindAddress: String = "127.0.0.1",
    private val port: Int = 0,
    private val parentScope: CoroutineScope? = null,
) {

    private val lock = Any()

    private var serverSocket: ServerSocket? = null
    private var internalScope: CoroutineScope? = null
    private var actualPort: Int = 0

    val boundPort: Int
        get() = synchronized(lock) { actualPort }

    suspend fun start(): Int = synchronized(lock) {
        if (actualPort > 0) {
            actualPort
        } else {
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(bindAddress, port))
            } catch (error: Throwable) {
                runCatching { socket.close() }
                throw error
            }
            val scope = CoroutineScope(SupervisorJob(parentScope?.coroutineContext?.get(Job)) + Dispatchers.IO)
            serverSocket = socket
            internalScope = scope
            actualPort = socket.localPort
            scope.launch { acceptLoop(socket, scope) }
            actualPort
        }
    }

    suspend fun stop() {
        val closing = synchronized(lock) {
            val socket = serverSocket
            val scope = internalScope
            serverSocket = null
            internalScope = null
            actualPort = 0
            socket to scope
        }
        try {
            closing.first?.close()
        } catch (ignored: IOException) {
        }
        closing.second?.cancel()
    }

    fun endpointFor(sessionId: String, afterSeq: Long): String {
        val encoded = runCatching { URLEncoder.encode(sessionId, Charsets.UTF_8) }.getOrElse { sessionId }
        return "$EVENT_STREAM_SERVER_SCHEME$bindAddress:${boundPort}$EVENT_STREAM_SERVER_ROUTE_PREFIX/$encoded?after_seq=$afterSeq"
    }

    private suspend fun acceptLoop(socket: ServerSocket, scope: CoroutineScope) {
        while (scope.isActive) {
            val client = try {
                socket.accept()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return
            }
            scope.launch { handleClient(client) }
        }
    }

    private suspend fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = EVENT_STREAM_SERVER_REQUEST_TIMEOUT_MS
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine()
            if (requestLine == null) return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val separator = line.indexOf(':')
                if (separator <= 0) continue
                headers[line.substring(0, separator).trim().lowercase()] =
                    line.substring(separator + 1).trim()
            }
            val fields = requestLine.split(' ').filter { it.isNotEmpty() }
            val method = fields.getOrNull(0).orEmpty()
            val target = fields.getOrNull(1).orEmpty()
            val queryIndex = target.indexOf('?')
            val path = if (queryIndex >= 0) target.substring(0, queryIndex) else target
            val query = if (queryIndex >= 0) target.substring(queryIndex) else null
            val sessionId = routeSessionId(path)
            if (sessionId == null) {
                writePlainResponse(socket, "404 Not Found", "not found")
                return
            }
            if (method != EVENT_STREAM_SERVER_GET) {
                writePlainResponse(socket, "405 Method Not Allowed", "method not allowed")
                return
            }
            val afterSeq = parseResumeCursor(headers[EVENT_STREAM_SERVER_LAST_EVENT_ID], query)
            val liveRunId = queryValue(query, EVENT_STREAM_SERVER_RUN_ID_KEY)
            val channel = SocketEventStreamChannel(socket)
            channel.sendText(eventStreamResponseHead())
            service.stream(sessionId, afterSeq, channel, liveRunId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun routeSessionId(path: String): String? {
        val prefix = "$EVENT_STREAM_SERVER_ROUTE_PREFIX/"
        if (!path.startsWith(prefix)) return null
        val raw = path.substring(prefix.length)
        if (raw.isEmpty() || raw.contains('/')) return null
        return try {
            URLDecoder.decode(raw, Charsets.UTF_8)
        } catch (error: Throwable) {
            raw
        }
    }

    private fun queryValue(query: String?, key: String): String? {
        val raw = query?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val body = if (raw.startsWith("?")) raw.substring(1) else raw
        if (body.isEmpty()) return null
        for (pair in body.split('&')) {
            if (pair.isEmpty()) continue
            val separator = pair.indexOf('=')
            val name = if (separator >= 0) pair.substring(0, separator) else pair
            if (name != key) continue
            val value = if (separator >= 0) pair.substring(separator + 1) else ""
            val decoded = runCatching { URLDecoder.decode(value, Charsets.UTF_8) }.getOrElse { value }
            return decoded.ifEmpty { null }
        }
        return null
    }

    private fun eventStreamResponseHead(): String =
        "HTTP/1.1 200 OK\r\n" +
            "Content-Type: text/event-stream\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Connection: keep-alive\r\n" +
            "X-Accel-Buffering: no\r\n" +
            "\r\n"

    private fun writePlainResponse(socket: Socket, status: String, body: String) {
        val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
        writer.write("HTTP/1.1 $status\r\n")
        writer.write("Content-Type: text/plain; charset=utf-8\r\n")
        writer.write("Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n")
        writer.write("Connection: close\r\n")
        writer.write("\r\n")
        writer.write(body)
        writer.flush()
    }
}
