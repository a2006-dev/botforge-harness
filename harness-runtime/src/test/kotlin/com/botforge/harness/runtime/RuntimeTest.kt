package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatMessage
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
import com.botforge.harness.core.Usage
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val FIXED_REPLY: String = "hello from fake model"

private class FixedGateway(
    private val reply: String,
    private val gate: CompletableDeferred<Unit>,
) : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        gate.await()
        emit(ModelStreamEvent.TextDelta(reply))
        emit(ModelStreamEvent.Done)
    }
}

private class NoopMemoryAdapter : MemoryAdapter {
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

private class EmptyToolRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class AllowAllPolicyEngine : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class UnavailableApprovalService : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class NoopSpillStore : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class DefaultAgentRuntimeTest {

    @Test
    fun singleTurnRunEmitsMessageProducedAndCompletes() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val memory = NoopMemoryAdapter()
        val runtime = DefaultAgentRuntime(
            modelGateway = FixedGateway(FIXED_REPLY, gate),
            toolRegistry = EmptyToolRegistry(),
            policyEngine = AllowAllPolicyEngine(),
            approvalService = UnavailableApprovalService(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = NoopSpillStore(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "hi",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val handle = runtime.run(request)
        val events = mutableListOf<AgentEvent>()
        val finished = CompletableDeferred<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            runtime.observe(handle.runId).collect { event ->
                events += event
                if (event is AgentEvent.RunFinished) finished.complete(Unit)
            }
        }
        gate.complete(Unit)
        val outcome = handle.await()
        finished.await()
        collector.cancel()
        val completed = assertNotNull(outcome as? RunResult.Completed)
        assertEquals(FIXED_REPLY, completed.finalText)
        val produced = assertNotNull(events.filterIsInstance<AgentEvent.MessageProduced>().firstOrNull())
        assertEquals(FIXED_REPLY, produced.text)
    }
}

class DefaultTokenMeterTest {

    @Test
    fun measureEstimatesInputFromMessageText() {
        val meter = DefaultTokenMeter()
        val measurement = meter.measure(listOf(ChatMessage.user("abcd")), emptyList())
        assertEquals(MESSAGE_OVERHEAD_TOKENS + 1, measurement.inputTokens)
        assertEquals(0, measurement.outputTokens)
        assertEquals(measurement.inputTokens, measurement.totalTokens)
        assertTrue(measurement.estimated)
        assertEquals(0, estimateText(""))
    }

    @Test
    fun recordUsageAnchorsSnapshot() {
        val meter = DefaultTokenMeter()
        val fresh = meter.snapshot("run-1")
        assertEquals(0, fresh.totalTokens)
        assertTrue(fresh.estimated)
        meter.recordUsage("run-1", Usage(inputTokens = 10, outputTokens = 5))
        val anchored = meter.snapshot("run-1")
        assertEquals(10, anchored.inputTokens)
        assertEquals(5, anchored.outputTokens)
        assertEquals(15, anchored.totalTokens)
        assertFalse(anchored.estimated)
    }
}
