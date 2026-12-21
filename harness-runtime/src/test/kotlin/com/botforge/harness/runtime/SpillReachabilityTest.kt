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
import com.botforge.harness.core.JsonSchema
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
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val SPILL_TOOL_NAME: String = "spill-tool"
private const val SPILL_CALL_ID: String = "call-spill-1"
private const val SPILL_PATH: String = "/tmp/harness-spill/call-spill-1.txt"
private const val SPILL_PAYLOAD_CHARS: Int = 20_000

private class SpillGateway : ModelGateway {

    private val index = AtomicInteger(0)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        if (index.getAndIncrement() == 0) {
            emit(ModelStreamEvent.ToolCallComplete(ToolCall(SPILL_CALL_ID, SPILL_TOOL_NAME)))
        } else {
            emit(ModelStreamEvent.TextDelta("done"))
        }
        emit(ModelStreamEvent.Done)
    }
}

private class SpillMemory : MemoryAdapter {

    val toolMessages: MutableList<String> = mutableListOf()

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String) {
        toolMessages += result
    }
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class RecordingSpillStore : SpillStore {

    val spilledCallIds: MutableList<String> = mutableListOf()
    val spilledContents: MutableList<String> = mutableListOf()

    override suspend fun spill(callId: String, content: String): String {
        spilledCallIds += callId
        spilledContents += content
        return SPILL_PATH
    }
}

private class LargeOutputExecutor : ToolExecutor {

    override val spec: ToolSpec =
        ToolSpec(name = SPILL_TOOL_NAME, description = "spill tool", parameters = JsonSchema.empty)

    var executions: Int = 0

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        executions += 1
        emit(ToolResult.Success(call.callId, "x".repeat(SPILL_PAYLOAD_CHARS)))
    }
}

private class SpillRegistry(private val executor: ToolExecutor) : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? =
        if (name == executor.spec.name) executor else null
    override fun list(): List<ToolSpec> = listOf(executor.spec)
}

private class SpillPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class SpillApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

class SpillReachabilityTest {

    @Test
    fun oversizedToolResultIsSpilledAndPathReturnedToModel() = runBlocking<Unit> {
        val memory = SpillMemory()
        val spillStore = RecordingSpillStore()
        val executor = LargeOutputExecutor()
        val runtime = DefaultAgentRuntime(
            modelGateway = SpillGateway(),
            toolRegistry = SpillRegistry(executor),
            policyEngine = SpillPolicy(),
            approvalService = SpillApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = spillStore,
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-spill")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "run the big tool",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val outcome = assertNotNull(runtime.run(request).await() as? RunResult.Completed)
        assertEquals("done", outcome.finalText)
        assertEquals(1, executor.executions)
        assertEquals(listOf(SPILL_CALL_ID), spillStore.spilledCallIds.toList())
        assertEquals(SPILL_PAYLOAD_CHARS, assertNotNull(spillStore.spilledContents.firstOrNull()).length)
        val rendered = assertNotNull(memory.toolMessages.firstOrNull())
        assertTrue(rendered.contains(SPILL_PATH), "rendered tool result did not include spill path: $rendered")
    }
}
