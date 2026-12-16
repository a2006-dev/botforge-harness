package com.botforge.harness.mcp

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class McpToolExecutorTest {

    private class FakeConnection(
        override val id: String,
        private val tools: List<McpTool> = emptyList(),
        private val result: McpCallResult = McpCallResult("", false),
        private val failure: Exception? = null,
    ) : McpConnection {
        val calls = mutableListOf<Pair<String, JsonObject>>()

        override suspend fun listTools(): List<McpTool> = tools

        override suspend fun callTool(name: String, args: JsonObject): McpCallResult {
            calls += name to args
            failure?.let { throw it }
            return result
        }

        override suspend fun close() = Unit
    }

    private val ctx = ToolContext(SessionKey("test", "bot", ChatType.PRIVATE, "chat-1"), "run-1", UserIdentity("u1", null))

    private val schema = JsonSchema.parse("""{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}""")

    private fun tool(name: String = "search") = McpTool(name = name, description = "Search docs", inputSchema = schema.raw)

    @Test
    fun specMapsToolFieldsAndSchema() {
        val executor = McpToolExecutor(FakeConnection("srv"), McpTool("search", "Search docs", schema.raw, readOnlyHint = true))
        assertEquals("mcp.srv.search", executor.spec.name)
        assertEquals("Search docs", executor.spec.description)
        assertEquals(schema.raw, executor.spec.parameters.toJson())
        assertEquals(ToolEffect.READ, executor.spec.effect)
        assertEquals(StreamableHttpMcpConnection.CALL_TIMEOUT_MS, executor.spec.timeoutMs)
        val writable = McpToolExecutor(FakeConnection("srv"), McpTool("write", "Write doc", JsonObject(emptyMap())))
        assertEquals(JsonSchema.empty, writable.spec.parameters)
        assertEquals(ToolEffect.WRITE, writable.spec.effect)
    }

    @Test
    fun executeEmitsSuccessAndFailureResults() = runBlocking {
        val call = ToolCall(callId = "call-1", name = "mcp.srv.search")
        val ok = FakeConnection("srv", result = McpCallResult("found 2 docs", false))
        assertEquals(
            listOf<ToolResult>(ToolResult.Success("call-1", "found 2 docs")),
            McpToolExecutor(ok, tool()).execute(call, ctx).toList(),
        )
        assertEquals(listOf<Pair<String, JsonObject>>("search" to JsonObject(emptyMap())), ok.calls)
        val error = FakeConnection("srv", result = McpCallResult("boom", true))
        assertEquals(
            listOf<ToolResult>(ToolResult.Failure("call-1", "boom")),
            McpToolExecutor(error, tool()).execute(call, ctx).toList(),
        )
        val blank = FakeConnection("srv", result = McpCallResult("  ", true))
        assertEquals(
            listOf<ToolResult>(ToolResult.Failure("call-1", "MCP tool search returned an error")),
            McpToolExecutor(blank, tool()).execute(call, ctx).toList(),
        )
        val thrown = FakeConnection("srv", failure = IllegalStateException("offline"))
        assertEquals(
            listOf<ToolResult>(ToolResult.Failure("call-1", "offline")),
            McpToolExecutor(thrown, tool()).execute(call, ctx).toList(),
        )
    }
}

class McpToolBridgeTest {

    private class FakeRegistry : ToolRegistry {
        val executors = LinkedHashMap<String, ToolExecutor>()

        override fun register(spec: ToolSpec, executor: ToolExecutor) {
            executors[spec.name] = executor
        }

        override fun unregister(name: String) {
            executors.remove(name)
        }

        override fun get(name: String): ToolExecutor? = executors[name]

        override fun list(): List<ToolSpec> = executors.values.map { it.spec }
    }

    private class ListConnection(override val id: String, private val tools: List<McpTool>) : McpConnection {
        override suspend fun listTools(): List<McpTool> = tools

        override suspend fun callTool(name: String, args: JsonObject): McpCallResult = McpCallResult("", false)

        override suspend fun close() = Unit
    }

    @Test
    fun registerServerRegistersAndUnregistersTools() = runBlocking {
        val registry = FakeRegistry()
        val bridge = McpToolBridge(registry)
        val connection = ListConnection("srv", listOf(McpTool("search", "Search docs", JsonObject(emptyMap()))))
        assertEquals(listOf("mcp.srv.search"), bridge.registerServer(connection))
        assertTrue(registry.executors.containsKey("mcp.srv.search"))
        assertEquals(listOf("mcp.srv.search"), bridge.toolNames("srv"))
        bridge.unregisterServer("srv")
        assertTrue(registry.executors.isEmpty())
        assertTrue(bridge.toolNames("srv").isEmpty())
    }
}
