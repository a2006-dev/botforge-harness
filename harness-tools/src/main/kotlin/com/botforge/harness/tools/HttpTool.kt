package com.botforge.harness.tools

import com.botforge.harness.core.DEFAULT_MAX_RESULT_CHARS
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.TOOL_RESULT_TRUNCATED_MARKER
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL

class HttpTool(
    override val maxResultChars: Int = DEFAULT_MAX_RESULT_CHARS,
) : ToolExecutor {

    override val spec: ToolSpec = ToolSpec(
        name = "http_get",
        description = "发起 HTTP GET 请求并返回响应体文本。",
        parameters = JsonSchema.objectOf(
            properties = mapOf(
                "url" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string")))),
                "headers" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string")))),
                "maxChars" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("integer")))),
            ),
            required = listOf("url"),
        ),
        effect = ToolEffect.READ,
        concurrencySafe = true,
        timeoutMs = 30_000,
    )

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(fetch(call))
    }

    private suspend fun fetch(call: ToolCall): ToolResult {
        val raw = call.argumentString("url")?.trim()
        if (raw.isNullOrEmpty()) return ToolResult.Failure(call.callId, "缺少参数 url")
        val limit = minOf(call.argumentInt("maxChars") ?: maxResultChars, maxResultChars)
        val headers = parseHeaders(call.argumentString("headers"))
        val url = try {
            URL(raw)
        } catch (error: MalformedURLException) {
            return ToolResult.Failure(call.callId, error.message ?: "URL 非法")
        }
        if (url.protocol != "http" && url.protocol != "https") {
            return ToolResult.Failure(call.callId, "不支持的 URL scheme")
        }
        return try {
            withContext(Dispatchers.IO) { request(call, url, headers, limit) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            ToolResult.Failure(call.callId, error.message ?: "请求失败")
        }
    }

    private fun request(call: ToolCall, url: URL, headers: Map<String, String>, limit: Int): ToolResult {
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = spec.timeoutMs.toInt()
            connection.readTimeout = spec.timeoutMs.toInt()
            connection.setRequestProperty("Accept", "*/*")
            headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            val status = connection.responseCode
            if (status !in 200..299) {
                val body = try {
                    connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                } catch (_: IOException) {
                    ""
                }
                return ToolResult.Failure(call.callId, "HTTP $status: ${body.take(512)}")
            }
            val body = connection.inputStream.use { stream ->
                stream.bufferedReader(Charsets.UTF_8).readText()
            }
            return ToolResult.Success(call.callId, truncate(body, limit))
        } finally {
            connection.disconnect()
        }
    }

    private fun truncate(body: String, limit: Int): String {
        if (body.length <= limit) return body
        return body.take(maxOf(limit, 0)) + TOOL_RESULT_TRUNCATED_MARKER
    }

    private fun parseHeaders(text: String?): Map<String, String> {
        if (text.isNullOrBlank()) return emptyMap()
        val element = runCatching { HarnessJson.parseToJsonElement(text) }.getOrNull() ?: return emptyMap()
        val obj = element as? JsonObject ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        obj.forEach { (key, value) ->
            val primitive = value as? JsonPrimitive ?: return@forEach
            if (!primitive.isString) return@forEach
            result[key] = primitive.content
        }
        return result
    }
}
