package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val INJECTED_REPLY: String = "injected reply"
private val INJECTED_IDS: List<String> = listOf("mem-1", "mem-2")

private class InjectedGateway : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(INJECTED_REPLY))
        emit(ModelStreamEvent.Done)
    }
}

private class InjectedMemory : MemoryAdapter {
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(
            renderedPrompt = "ctx",
            contextUsage = 0.0,
            injectedMemoryIds = INJECTED_IDS,
        )
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class InjectedRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class InjectedPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class InjectedApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class InjectedSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class MemoryInjectedEventTest {

    @Test
    fun injectedMemoryIdsAreReportedAsEvent() = runBlocking<Unit> {
        val memory = InjectedMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = InjectedGateway(),
            toolRegistry = InjectedRegistry(),
            policyEngine = InjectedPolicy(),
            approvalService = InjectedApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = InjectedSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-memory-injected")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "use memory",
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
        val outcome = handle.await()
        finished.await()
        collector.cancel()
        assertEquals(INJECTED_REPLY, assertNotNull(outcome as? RunResult.Completed).finalText)
        val injected = assertNotNull(events.filterIsInstance<AgentEvent.MemoryInjected>().firstOrNull())
        assertEquals(INJECTED_IDS, injected.memoryIds)
    }
}
