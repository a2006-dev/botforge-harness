package com.botforge.harness.adapters.qq

import com.botforge.harness.core.HarnessJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

enum class QqGatewayStatus { IDLE, CONNECTING, ONLINE, RECONNECTING, OFFLINE }

class QqGateway(
    private val api: QqOpenApi,
    private val intents: Int,
    private val botAccountId: String,
    private val onStatus: (QqGatewayStatus) -> Unit = {},
    private val onEvent: (QqDecodedMessage) -> Unit = {},
) {

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var running = false
    private var loopJob: Job? = null
    private var heartbeatJob: Job? = null
    private var connection: QqWebSocketConnection? = null
    private var sessionId: String? = null
    private var sequence: Int? = null
    private var awaitingAck = false
    private var lastReadyAt = 0L
    private var attempt = 0
    private var currentStatus = QqGatewayStatus.IDLE

    val status: QqGatewayStatus
        get() = synchronized(lock) { currentStatus }

    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
        }
        emitStatus(QqGatewayStatus.CONNECTING)
        synchronized(lock) {
            loopJob = scope.launch { runLoop() }
        }
    }

    fun stop() {
        val alreadyStopped = synchronized(lock) {
            val previous = running
            running = false
            previous
        }
        if (!alreadyStopped) {
            emitStatus(QqGatewayStatus.OFFLINE)
            return
        }
        heartbeatJob?.cancel()
        heartbeatJob = null
        loopJob?.cancel()
        loopJob = null
        val open = synchronized(lock) {
            val previous = connection
            connection = null
            sessionId = null
            sequence = null
            awaitingAck = false
            previous
        }
        runCatching { open?.close(1000) }
        emitStatus(QqGatewayStatus.OFFLINE)
    }

    private fun emitStatus(status: QqGatewayStatus) {
        synchronized(lock) { currentStatus = status }
        runCatching { onStatus(status) }
    }

    private fun isRunning(): Boolean = synchronized(lock) { running }

    private suspend fun runLoop() {
        while (isRunning()) {
            emitStatus(if (synchronized(lock) { sessionId } != null) QqGatewayStatus.RECONNECTING else QqGatewayStatus.CONNECTING)
            var opened: QqWebSocketConnection? = null
            try {
                val url = resolveGatewayUrl()
                val current = QqWebSocketConnection.open(URI(url))
                opened = current
                synchronized(lock) { connection = current }
                readLoop(current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (credential: QqCredentialError) {
                closeConnection(opened)
                synchronized(lock) {
                    running = false
                    sessionId = null
                    sequence = null
                }
                emitStatus(QqGatewayStatus.OFFLINE)
                return
            } catch (error: Throwable) {
            } finally {
                heartbeatJob?.cancel()
                heartbeatJob = null
                closeConnection(opened)
            }
            if (!isRunning()) return
            emitStatus(QqGatewayStatus.RECONNECTING)
            delay(nextDelayMs())
        }
    }

    private fun resolveGatewayUrl(): String {
        val data = api.request("GET", "/gateway")
        val url = data["url"]?.jsonPrimitive?.contentOrNull
        if (url.isNullOrBlank()) throw QqApiError("gateway url missing", null)
        return url
    }

    private suspend fun readLoop(connection: QqWebSocketConnection) {
        while (isRunning()) {
            val text = connection.readText() ?: return
            val payload = runCatching { HarnessJson.parseToJsonElement(text) as? JsonObject }
                .getOrNull() ?: continue
            handlePayload(connection, payload)
        }
    }

    private fun handlePayload(connection: QqWebSocketConnection, payload: JsonObject) {
        when (payload["op"]?.jsonPrimitive?.intOrNull) {
            OP_HELLO -> handleHello(connection, payload)
            OP_HEARTBEAT_ACK -> synchronized(lock) { awaitingAck = false }
            OP_HEARTBEAT -> sendHeartbeat(connection)
            OP_DISPATCH -> handleDispatch(payload)
            OP_RECONNECT -> runCatching { connection.close(RECONNECT_CLOSE_CODE, "reconnect") }
            OP_INVALID_SESSION -> {
                synchronized(lock) {
                    sessionId = null
                    sequence = null
                }
                runCatching { connection.close(RECONNECT_CLOSE_CODE, "invalid session") }
            }
            else -> {
            }
        }
    }

    private fun handleHello(connection: QqWebSocketConnection, payload: JsonObject) {
        val data = payload["d"] as? JsonObject
        val intervalSeconds = (data?.get("heartbeat_interval") as? JsonPrimitive)
            ?.contentOrNull?.toLongOrNull() ?: DEFAULT_HEARTBEAT_SECONDS
        val token = "QQBot " + api.accessToken()
        val resumeSession = synchronized(lock) { sessionId }
        val resumeSeq = synchronized(lock) { sequence }
        if (resumeSession != null && resumeSeq != null) {
            sendFrame(
                connection,
                frame(
                    OP_RESUME,
                    buildJsonObject {
                        this.put("token", JsonPrimitive(token))
                        this.put("session_id", JsonPrimitive(resumeSession))
                        this.put("seq", JsonPrimitive(resumeSeq))
                    },
                ),
            )
        } else {
            sendFrame(
                connection,
                frame(
                    OP_IDENTIFY,
                    buildJsonObject {
                        this.put("token", JsonPrimitive(token))
                        this.put("intents", JsonPrimitive(intents))
                        this.put("shard", buildJsonArray {
                            this.add(JsonPrimitive(0))
                            this.add(JsonPrimitive(1))
                        })
                    },
                ),
            )
        }
        startHeartbeat(connection, intervalSeconds)
    }

    private fun startHeartbeat(connection: QqWebSocketConnection, intervalSeconds: Long) {
        heartbeatJob?.cancel()
        synchronized(lock) { awaitingAck = false }
        val intervalMs = if (intervalSeconds > 0) intervalSeconds * 1000L else DEFAULT_HEARTBEAT_SECONDS * 1000L
        heartbeatJob = scope.launch {
            while (isRunning()) {
                delay(intervalMs)
                if (!isRunning()) return@launch
                val stalled = synchronized(lock) { awaitingAck }
                if (stalled) {
                    runCatching { connection.close(RECONNECT_CLOSE_CODE, "heartbeat timeout") }
                    return@launch
                }
                sendHeartbeat(connection)
            }
        }
    }

    private fun sendHeartbeat(connection: QqWebSocketConnection) {
        val seq = synchronized(lock) {
            awaitingAck = true
            sequence
        }
        sendFrame(
            connection,
            frame(OP_HEARTBEAT, seq?.let { JsonPrimitive(it) } ?: JsonNull),
        )
    }

    private fun handleDispatch(payload: JsonObject) {
        payload["s"]?.jsonPrimitive?.intOrNull?.let { seq -> synchronized(lock) { sequence = seq } }
        when (payload["t"]?.jsonPrimitive?.contentOrNull) {
            EVENT_READY -> {
                val readySession = ((payload["d"] as? JsonObject)?.get("session_id") as? JsonPrimitive)
                    ?.contentOrNull
                synchronized(lock) {
                    sessionId = readySession
                    awaitingAck = false
                    lastReadyAt = System.currentTimeMillis()
                    attempt = 0
                }
                emitStatus(QqGatewayStatus.ONLINE)
            }
            EVENT_RESUMED -> {
                synchronized(lock) {
                    awaitingAck = false
                    lastReadyAt = System.currentTimeMillis()
                    attempt = 0
                }
                emitStatus(QqGatewayStatus.ONLINE)
            }
            else -> {
                val decoded = QqEventDecoder.decode(payload, botAccountId)
                if (decoded != null) runCatching { onEvent(decoded) }
            }
        }
    }

    private fun sendFrame(connection: QqWebSocketConnection, text: String) {
        runCatching { connection.sendText(text) }
    }

    private fun frame(op: Int, data: JsonElement): String = HarnessJson.encode(
        buildJsonObject {
            this.put("op", JsonPrimitive(op))
            this.put("d", data)
        },
    )

    private fun closeConnection(target: QqWebSocketConnection?) {
        if (target == null) return
        synchronized(lock) {
            if (connection === target) connection = null
        }
        runCatching { target.close(1000) }
    }

    private fun nextDelayMs(): Long = synchronized(lock) {
        val stable = lastReadyAt > 0L && System.currentTimeMillis() - lastReadyAt >= STABLE_THRESHOLD_MS
        if (stable) attempt = 0
        lastReadyAt = 0L
        val index = minOf(attempt, RECONNECT_DELAYS.size - 1)
        attempt += 1
        RECONNECT_DELAYS[index]
    }

    private companion object {
        const val DEFAULT_HEARTBEAT_SECONDS = 45L
        const val STABLE_THRESHOLD_MS = 30_000L
        const val RECONNECT_CLOSE_CODE = 4000
        const val OP_DISPATCH = 0
        const val OP_HEARTBEAT = 1
        const val OP_IDENTIFY = 2
        const val OP_RESUME = 6
        const val OP_RECONNECT = 7
        const val OP_INVALID_SESSION = 9
        const val OP_HELLO = 10
        const val OP_HEARTBEAT_ACK = 11
        const val EVENT_READY = "READY"
        const val EVENT_RESUMED = "RESUMED"
        val RECONNECT_DELAYS = longArrayOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L, 60_000L)
    }
}
