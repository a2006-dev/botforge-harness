package com.botforge.harness.mcp

import com.botforge.harness.core.JsonSchema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class StreamableHttpMcpConnection(
    override val id: String,
    private val config: McpServerConfig,
    private val transport: StreamableHttpTransport = StreamableHttpTransport(
        endpoint = config.endpoint,
        bearerToken = config.bearerToken,
        extraHeaders = config.headers,
    ),
) : McpConnection {

    @Volatile
    private var closed: Boolean = false

    private val callMutex = Mutex()

    internal fun isClosed(): Boolean = closed

    suspend fun initialize(): List<McpTool> {
        val params = buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            put("capabilities", buildJsonObject { })
            put("clientInfo", buildJsonObject {
                put("name", "botforge-harness")
                put("version", "0.1.0")
            })
        }
        withTransportTimeout(CONNECT_TIMEOUT_MS) {
            transport.request("initialize", params, CONNECT_TIMEOUT_MS)
        }
        withTransportTimeout(CONNECT_TIMEOUT_MS) {
            transport.notify("notifications/initialized", null, CONNECT_TIMEOUT_MS)
        }
        return listTools()
    }

    override suspend fun listTools(): List<McpTool> {
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            val params = if (cursor.isNullOrEmpty()) JsonObject(emptyMap()) else buildJsonObject {
                put("cursor", cursor!!)
            }
            val result = withTransportTimeout(CONNECT_TIMEOUT_MS) {
                transport.request("tools/list", params, CONNECT_TIMEOUT_MS)
            } as? JsonObject ?: break
            result.objectsOf("tools").forEach { item ->
                val name = item.stringOf("name").orEmpty()
                if (name.isEmpty()) return@forEach
                val annotations = item["annotations"] as? JsonObject
                val readOnly = (annotations?.get("readOnlyHint") as? JsonPrimitive)
                    ?.content?.toBooleanStrictOrNull() ?: false
                tools += McpTool(
                    name = name,
                    description = item.stringOf("description").orEmpty(),
                    inputSchema = (item["inputSchema"] as? JsonObject) ?: JsonSchema.empty.raw,
                    readOnlyHint = readOnly,
                )
            }
            cursor = result.stringOf("nextCursor")?.takeIf { it.isNotEmpty() }
            pages += 1
            if (cursor == null || pages >= MAX_TOOL_PAGES) break
        }
        val allow = config.toolsAllow ?: return tools
        return tools.filter { it.name in allow }
    }

    override suspend fun callTool(name: String, args: JsonObject): McpCallResult {
        if (closed) throw McpDisconnectedException("MCP connection ${config.id} is closed")
        callMutex.withLock {
            if (closed) throw McpDisconnectedException("MCP connection ${config.id} is closed")
            val params = buildJsonObject {
                put("name", name)
                put("arguments", args)
            }
            val result = try {
                withTransportTimeout(CALL_TIMEOUT_MS) {
                    transport.request("tools/call", params, CALL_TIMEOUT_MS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: McpException) {
                if (!isRetryable(e)) throw e
                retryOnce(name, params, e)
            }
            return parseCallResult(result)
        }
    }

    private fun isRetryable(error: McpException): Boolean {
        val status = error.status
        if (status != null) return status in 500..599
        if (error.code != null) return false
        return error.cause is java.io.IOException
    }

    private fun retryOnce(name: String, params: JsonObject, first: McpException): JsonElement {
        return try {
            transport.request("tools/call", params, CALL_TIMEOUT_MS)
        } catch (e: Exception) {
            throw McpException(
                "MCP tool $name failed: ${first.message}; retry failed: ${e.message}",
                code = (e as? McpException)?.code,
                status = (e as? McpException)?.status,
                cause = e,
            )
        }
    }

    private fun parseCallResult(result: JsonElement): McpCallResult {
        val obj = result as? JsonObject ?: return McpCallResult(result.toString(), false)
        val content = jsonContentText(obj["content"] as? JsonArray)
        val isError = (obj["isError"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
        return McpCallResult(content = content, isError = isError)
    }

    override suspend fun close() {
        if (closed) return
        closed = true
    }

    companion object {
        const val CONNECT_TIMEOUT_MS: Long = 15_000
        const val CALL_TIMEOUT_MS: Long = 60_000
        const val PROTOCOL_VERSION: String = "2025-03-26"
        const val MAX_TOOL_PAGES: Int = 50
    }
}
