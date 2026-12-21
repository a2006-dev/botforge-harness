package com.botforge.harness.runtime

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SpillStore
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val TRACE_REPLY: String = "trace reply"

private class TraceGateway : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(TRACE_REPLY))
        emit(ModelStreamEvent.Done)
    }
}

private class TraceMemory : MemoryAdapter {
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class TraceRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class TracePolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class TraceApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class TraceSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class TraceStoreTest {

    @Test
    fun successfulRunAppendsSingleJsonLineWithLatencies() = runBlocking<Unit> {
        val file = Files.createTempFile("harness-trace", ".jsonl")
        try {
            val memory = TraceMemory()
            val runtime = DefaultAgentRuntime(
                modelGateway = TraceGateway(),
                toolRegistry = TraceRegistry(),
                policyEngine = TracePolicy(),
                approvalService = TraceApproval(),
                memoryAdapter = memory,
                contextManager = DefaultContextManager(memory),
                systemPromptBuilder = DefaultSystemPromptBuilder(),
                tokenMeter = DefaultTokenMeter(),
                resultPruner = DefaultToolResultPruner(),
                spillStore = TraceSpill(),
                sessionQueue = DefaultSessionQueue(),
                sessionManager = DefaultSessionManager(),
                scope = this,
                traceSink = JsonlTraceStore(file),
            )
            val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-trace")
            val request = RunRequest(
                session = session,
                input = InboundMessage(
                    session = session,
                    messageId = "m1",
                    text = "trace me",
                    sender = UserIdentity("u1", "Alice"),
                ),
            )
            val outcome = assertNotNull(runtime.run(request).await() as? RunResult.Completed)
            assertEquals(TRACE_REPLY, outcome.finalText)
            val lines = Files.readAllLines(file).filter { it.isNotBlank() }
            assertEquals(1, lines.size)
            val parsed = assertNotNull(Json.parseToJsonElement(lines[0]) as? JsonObject)
            assertEquals(session.chatId, parsed.getValue("sessionId").jsonPrimitive.content)
            val latencies = listOf("queueMs", "memoryRetrievalMs", "modelMs", "toolMs", "totalMs")
            for (field in latencies) {
                val value = assertNotNull(parsed[field], "missing field $field").jsonPrimitive.long
                assertTrue(value >= 0L, "$field was $value")
            }
            assertEquals(0L, parsed.getValue("toolMs").jsonPrimitive.long)
            val ttft = assertNotNull(parsed["ttftMs"], "missing field ttftMs").jsonPrimitive.long
            assertTrue(ttft >= 0L, "ttftMs was $ttft")
            val promptChars = assertNotNull(parsed["promptChars"], "missing field promptChars").jsonPrimitive.int
            assertTrue(promptChars >= 0, "promptChars was $promptChars")
            assertEquals(7, promptChars)
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
