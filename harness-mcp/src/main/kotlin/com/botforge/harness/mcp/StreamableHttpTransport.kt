package com.botforge.harness.mcp

import com.botforge.harness.core.HarnessJson
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class StreamableHttpTransport(
    private val endpoint: String,
    private val bearerToken: String? = null,
    private val extraHeaders: Map<String, String> = emptyMap(),
) {
    private val ids = AtomicLong(0)

    @Volatile
    private var sessionId: String? = null

    fun request(method: String, params: JsonObject?, timeoutMs: Long): JsonElement {
        val id = ids.incrementAndGet()
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        val text = post(body, timeoutMs)
        val root = selectResponse(text, id)
        val error = root["error"]
        if (error != null && error !is JsonNull) throw rpcError(error)
        return root["result"] ?: JsonObject(emptyMap())
    }

    fun notify(method: String, params: JsonObject?, timeoutMs: Long) {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            if (params != null) put("params", params)
        }
        post(body, timeoutMs)
    }

    private fun post(body: JsonObject, timeoutMs: Long): String {
        val connection = try {
            URL(endpoint).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw McpException("cannot open MCP endpoint $endpoint: ${e.message}", cause = e)
        }
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            val timeout = timeoutMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.useCaches = false
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json, text/event-stream")
            bearerToken?.takeIf { it.isNotBlank() }?.let {
                connection.setRequestProperty("Authorization", "Bearer $it")
            }
            sessionId?.let { connection.setRequestProperty("Mcp-Session-Id", it) }
            extraHeaders.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            val payload = HarnessJson.encode(body).toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            connection.getHeaderField("Mcp-Session-Id")?.takeIf { it.isNotBlank() }?.let { sessionId = it }
            if (status !in 200..299) {
                throw McpException("MCP endpoint returned HTTP $status: ${text.take(400)}", status = status)
            }
            return text
        } catch (e: McpException) {
            throw e
        } catch (e: Exception) {
            throw McpException("MCP request to $endpoint failed: ${e.message}", cause = e)
        } finally {
            connection.disconnect()
        }
    }

    private fun selectResponse(text: String, id: Long): JsonObject {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return JsonObject(emptyMap())
        if (trimmed.startsWith("{")) {
            return checkSingleObject(trimmed, id)
        }
        val messages = sseMessages(trimmed)
        messages.forEach { message ->
            val messageId = (message["id"] as? JsonPrimitive)?.content
            if (messageId != null && messageId.toLongOrNull() == id) return message
        }
        throw McpException("MCP SSE stream contained no response for request id $id")
    }

    private fun checkSingleObject(payload: String, id: Long): JsonObject {
        val root = parseJson(payload)
        val obj = root as? JsonObject
            ?: throw McpException("MCP endpoint returned unexpected body: ${payload.take(200)}")
        val foundId = (obj["id"] as? JsonPrimitive)?.content
        if (foundId != null && foundId.toLongOrNull() != id) {
            throw McpException("MCP response id mismatch: expected $id, got $foundId")
        }
        return obj
    }

    private fun sseMessages(text: String): List<JsonObject> {
        val messages = mutableListOf<JsonObject>()
        val dataLines = mutableListOf<String>()
        fun flush() {
            if (dataLines.isEmpty()) return
            val payload = dataLines.joinToString("\n")
            dataLines.clear()
            if (payload.isBlank()) return
            val parsed = parseJson(payload)
            when (parsed) {
                is JsonObject -> messages += parsed
                is JsonArray -> parsed.forEach { element ->
                    (element as? JsonObject)?.let { messages += it }
                }
                else -> throw McpException("MCP SSE payload is not a JSON-RPC object: ${payload.take(200)}")
            }
        }
        text.lineSequence().forEach { raw ->
            val line = raw.trimEnd()
            when {
                line.isEmpty() -> flush()
                line.startsWith(":") -> Unit
                else -> {
                    val colon = line.indexOf(':')
                    val field = if (colon >= 0) line.substring(0, colon) else line
                    val value = if (colon >= 0) line.substring(colon + 1).removePrefix(" ") else ""
                    if (field == "data") dataLines += value
                }
            }
        }
        flush()
        return messages
    }

    private fun parseJson(payload: String): JsonElement =
        try {
            HarnessJson.parseToJsonElement(payload)
        } catch (e: Exception) {
            throw McpException("MCP endpoint returned non JSON body: ${payload.take(200)}", cause = e)
        }

    private fun rpcError(error: JsonElement): McpException {
        val obj = error as? JsonObject ?: return McpException("MCP error: $error")
        val code = (obj["code"] as? JsonPrimitive)?.content?.toIntOrNull()
        val message = (obj["message"] as? JsonPrimitive)?.content ?: "unknown MCP error"
        return McpException(message, code)
    }
}

internal suspend fun <T> withTransportTimeout(timeoutMs: Long, block: () -> T): T =
    withContext(Dispatchers.IO) {
        try {
            withTimeout(timeoutMs) { block() }
        } catch (e: TimeoutCancellationException) {
            throw McpTimeoutException("MCP request timed out after ${timeoutMs}ms", cause = e)
        }
    }

internal fun JsonObject.stringOf(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.objectsOf(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

internal fun jsonContentText(content: JsonArray?): String =
    content.orEmpty().mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull element.toString()
        when (item.stringOf("type")) {
            "text" -> item.stringOf("text")
            else -> item.toString()
        }
    }.joinToString("\n")
