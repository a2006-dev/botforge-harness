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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val MODEL_TIMEOUT_TEST_MS: Long = 200L

private class StallingGateway(private val cancelled: AtomicBoolean) : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        try {
            emit(ModelStreamEvent.TextDelta("partial"))
            awaitCancellation()
        } finally {
            cancelled.set(true)
        }
    }
}

private class TimeoutMemory : MemoryAdapter {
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

private class TimeoutRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class TimeoutPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class TimeoutApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class TimeoutSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class ModelTimeoutTest {

    @Test
    fun stalledModelStreamFailsRunAtDeadlineAndCancelsFlow() = runBlocking<Unit> {
        val cancelled = AtomicBoolean(false)
        val memory = TimeoutMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = StallingGateway(cancelled),
            toolRegistry = TimeoutRegistry(),
            policyEngine = TimeoutPolicy(),
            approvalService = TimeoutApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = TimeoutSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            modelTimeoutMs = MODEL_TIMEOUT_TEST_MS,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-timeout")
        val outcome = runtime.run(
            RunRequest(
                session = session,
                input = InboundMessage(
                    session = session,
                    messageId = "m1",
                    text = "hi",
                    sender = UserIdentity("u1", "Alice"),
                ),
            ),
        ).await()
        val failed = assertNotNull(outcome as? RunResult.Failed, "expected Failed but was $outcome")
        assertTrue(failed.error is IllegalStateException)
        assertTrue(cancelled.get(), "model stream was not cancelled")
    }
}
