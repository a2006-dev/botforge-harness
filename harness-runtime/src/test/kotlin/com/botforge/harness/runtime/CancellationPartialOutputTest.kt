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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val PARTIAL_PREFIX: String = "partial prefix text"
private const val CANCEL_WAIT_MS: Long = 5_000L

private class CancellableGateway(
    private val started: CompletableDeferred<Unit>,
) : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(PARTIAL_PREFIX))
        started.complete(Unit)
        awaitCancellation()
    }
}

private class PartialOutputMemory : MemoryAdapter {

    val assistantMessages: MutableList<String> = mutableListOf()

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String) {
        assistantMessages += text
    }
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class CancelRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class CancelPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class CancelApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class CancelSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class CancellationPartialOutputTest {

    @Test
    fun cancelMidStreamPersistsProducedPrefix() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val memory = PartialOutputMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = CancellableGateway(started),
            toolRegistry = CancelRegistry(),
            policyEngine = CancelPolicy(),
            approvalService = CancelApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = CancelSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-cancel")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "stream please",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val handle = runtime.run(request)
        withTimeout(CANCEL_WAIT_MS) { started.await() }
        assertTrue(runtime.cancel(handle.runId))
        val outcome = withTimeout(CANCEL_WAIT_MS) { handle.await() }
        assertNotNull(outcome as? RunResult.Cancelled, "expected Cancelled but was $outcome")
        val persisted = assertNotNull(memory.assistantMessages.firstOrNull())
        assertTrue(persisted.contains(PARTIAL_PREFIX), "persisted text was: $persisted")
        assertEquals(1, memory.assistantMessages.size)
    }
}
