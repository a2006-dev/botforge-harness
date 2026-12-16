package com.botforge.harness.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.FlowCollector
import com.botforge.harness.core.HarnessJson
import kotlinx.serialization.json.JsonObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class HttpTransport(
    private val timeoutMs: Long = 30_000L,
) {

    suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): String {
        val connection = open(url, headers, body)
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw httpError(connection, status)
            return connection.inputStream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun postSse(
        url: String,
        headers: Map<String, String>,
        body: String,
        onPayload: suspend (SsePayload) -> Boolean,
    ) {
        val connection = open(url, headers, body)
        var stream: InputStream? = null
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw httpError(connection, status)
            stream = connection.inputStream
            val parser = SseStreamParser(onPayload)
            val reader = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8))
            while (true) {
                currentCoroutineContext().ensureActive()
                val line = reader.readLine() ?: break
                parser.feed(line)
                if (parser.done) break
            }
            if (!parser.done) parser.finish()
        } finally {
            runCatching { stream?.close() }
            connection.disconnect()
        }
    }

    private fun open(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.doInput = true
        connection.connectTimeout = timeoutMs.toInt()
        connection.readTimeout = timeoutMs.toInt()
        connection.setRequestProperty("Content-Type", "application/json")
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        try {
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        } catch (error: IOException) {
            val status = runCatching { connection.responseCode }.getOrDefault(-1)
            if (status !in 200..299 && status > 0) {
                throw httpError(connection, status)
            }
            connection.disconnect()
            throw error
        }
        return connection
    }

    private fun httpError(connection: HttpURLConnection, status: Int): ModelHttpException {
        val errorBody = runCatching {
            connection.errorStream?.use { it.readBytes().toString(StandardCharsets.UTF_8) }
        }.getOrNull() ?: ""
        return ModelHttpException(status = status, responseBody = errorBody)
    }
}

data class SsePayload(val data: String, val eventName: String)

internal class SseStreamParser(
    private val onPayload: suspend (SsePayload) -> Boolean,
) {
    private val data = StringBuilder()
    private var eventName = ""
    var done: Boolean = false
        private set

    suspend fun feed(line: String) {
        if (done) return
        when {
            line.isEmpty() -> dispatch()
            line.startsWith(":") -> Unit
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
            }
            line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
            else -> Unit
        }
    }

    suspend fun finish() {
        if (!done) dispatch()
    }

    private suspend fun dispatch() {
        if (data.isEmpty()) {
            eventName = ""
            return
        }
        val payload = data.toString()
        data.setLength(0)
        val name = eventName
        eventName = ""
        if (!onPayload(SsePayload(payload, name))) done = true
    }
}

open class BaseProvider(
    protected val baseUrl: String,
    protected val apiKey: String,
    protected val extraHeaders: Map<String, String>,
    protected val firstByteTimeoutMs: Long,
    maxRetries: Int,
) {
    protected val transport = HttpTransport(firstByteTimeoutMs)
    protected val retryPolicy = RetryPolicy(maxRetries = maxRetries)

    protected suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        body: String,
    ): String = transport.postJson(url, headers, body)

    protected suspend fun streamRequest(
        url: String,
        headers: Map<String, String>,
        body: String,
        onPayload: suspend (SsePayload) -> Boolean,
    ) {
        transport.postSse(url, headers, body, onPayload)
    }

    protected fun mergeHeaders(authHeaders: Map<String, String>): Map<String, String> = buildMap {
        putAll(authHeaders)
        putAll(extraHeaders)
    }
}

internal suspend fun <T> FlowCollector<T>.emitAll(items: List<T>) {
    items.forEach { emit(it) }
}

internal fun decodeOrNull(payload: String): JsonObject? =
    runCatching { HarnessJson.parseToJsonElement(payload) as? JsonObject }.getOrNull()
