package com.botforge.harness.mcp

import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class McpToolBridge(
    private val registry: ToolRegistry,
) {
    private val registered = LinkedHashMap<String, MutableList<String>>()

    suspend fun registerServer(connection: McpConnection): List<String> {
        unregisterServer(connection.id)
        val names = mutableListOf<String>()
        connection.listTools().forEach { tool ->
            val executor = McpToolExecutor(connection, tool)
            registry.register(executor.spec, executor)
            names += executor.spec.name
        }
        registered[connection.id] = names
        return names
    }

    fun unregisterServer(serverId: String) {
        val names = registered.remove(serverId) ?: return
        names.forEach { registry.unregister(it) }
    }

    fun toolNames(serverId: String): List<String> = registered[serverId]?.toList().orEmpty()
}

class McpToolExecutor(
    private val connection: McpConnection,
    private val tool: McpTool,
) : ToolExecutor {

    override val spec: ToolSpec = ToolSpec(
        name = "mcp.${connection.id}.${tool.name}",
        description = tool.description,
        parameters = if (tool.inputSchema.isEmpty()) JsonSchema.empty else JsonSchema(tool.inputSchema),
        effect = if (tool.readOnlyHint) ToolEffect.READ else ToolEffect.WRITE,
        approval = ApprovalMode.INHERIT,
        tier = PrivilegeTier.NORMAL,
        timeoutMs = StreamableHttpMcpConnection.CALL_TIMEOUT_MS,
    )

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        val result = try {
            val response = connection.callTool(tool.name, call.arguments)
            if (response.isError) {
                ToolResult.Failure(call.callId, response.content.ifBlank { "MCP tool ${tool.name} returned an error" })
            } else {
                ToolResult.Success(call.callId, response.content)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.Failure(call.callId, e.message ?: e::class.simpleName ?: "MCP call failed")
        }
        emit(result)
    }
}
