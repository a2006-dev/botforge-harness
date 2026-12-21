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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val ASYNC_REPLY: String = "async extraction reply"
private const val ASYNC_AWAIT_TIMEOUT_MS: Long = 5_000L

private class AsyncExtractionGateway : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(ASYNC_REPLY))
        emit(ModelStreamEvent.Done)
    }
}

private class HangingExtractionMemory : MemoryAdapter {
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    override suspend fun extractMemories(session: SessionKey) {
        awaitCancellation()
    }
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class AsyncRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class AsyncPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class AsyncApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class AsyncSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class AsyncExtractionTest {

    @Test
    fun hangingMemoryExtractionDoesNotDelayRunCompletion() = runBlocking<Unit> {
        val memory = HangingExtractionMemory()
        val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val runtime = DefaultAgentRuntime(
            modelGateway = AsyncExtractionGateway(),
            toolRegistry = AsyncRegistry(),
            policyEngine = AsyncPolicy(),
            approvalService = AsyncApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = AsyncSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = runtimeScope,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-async-extract")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "remember this",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val handle = runtime.run(request)
        val outcome = withTimeout(ASYNC_AWAIT_TIMEOUT_MS) { handle.await() }
        val completed = assertNotNull(outcome as? RunResult.Completed, "expected Completed but was $outcome")
        assertEquals(ASYNC_REPLY, completed.finalText)
        runtimeScope.cancel()
    }
}
