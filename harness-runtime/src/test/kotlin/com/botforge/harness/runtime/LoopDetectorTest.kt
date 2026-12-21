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

private const val LOOP_TOOL_NAME: String = "loop-tool"
private const val LOOP_OUTPUT: String = "loop-output"

private class LoopGateway : ModelGateway {

    private val index = AtomicInteger(0)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val next = index.getAndIncrement()
        if (next < 3) {
            emit(ModelStreamEvent.ToolCallComplete(ToolCall("call-$next", LOOP_TOOL_NAME)))
        } else {
            emit(ModelStreamEvent.TextDelta("done"))
        }
        emit(ModelStreamEvent.Done)
    }
}

private class LoopMemory : MemoryAdapter {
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

private class LoopExecutor : ToolExecutor {

    override val spec: ToolSpec =
        ToolSpec(name = LOOP_TOOL_NAME, description = "loop tool", parameters = JsonSchema.empty)

    val executions: AtomicInteger = AtomicInteger(0)

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        executions.incrementAndGet()
        emit(ToolResult.Success(call.callId, LOOP_OUTPUT))
    }
}

private class LoopRegistry(private val executor: ToolExecutor) : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? =
        if (name == executor.spec.name) executor else null
    override fun list(): List<ToolSpec> = listOf(executor.spec)
}

private class LoopPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class LoopApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class LoopSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class LoopDetectorTest {

    @Test
    fun threeIdenticalCallsWithDistinctCallIdsAbortWithLoopFailure() = runBlocking<Unit> {
        val memory = LoopMemory()
        val executor = LoopExecutor()
        val runtime = DefaultAgentRuntime(
            modelGateway = LoopGateway(),
            toolRegistry = LoopRegistry(executor),
            policyEngine = LoopPolicy(),
            approvalService = LoopApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = LoopSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-loop")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "keep calling",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val outcome = runtime.run(request).await()
        val failed = assertNotNull(outcome as? RunResult.Failed, "expected Failed but was $outcome")
        val error = assertNotNull(failed.error as? IllegalStateException)
        assertTrue(error.message.orEmpty().contains("loop"), "unexpected message: ${error.message}")
        assertTrue(executor.executions.get() < 3, "tool executed ${executor.executions.get()} times")
        assertEquals(2, executor.executions.get())
    }
}
