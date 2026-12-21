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
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val EXTRACTION_REPLY: String = "extraction reply"
private const val EXTRACTION_POLL_LIMIT: Int = 1_000

private val EXTRACTION_SESSION: SessionKey = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-extract")

private class ExtractionGateway : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(EXTRACTION_REPLY))
        emit(ModelStreamEvent.Done)
    }
}

private class CountingMemoryAdapter : MemoryAdapter {
    val extractions = AtomicInteger(0)
    val extractedSessions = mutableListOf<SessionKey>()

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = "context", contextUsage = 0.0)

    override suspend fun extractMemories(session: SessionKey) {
        extractions.incrementAndGet()
        extractedSessions.add(session)
    }

    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)

    override suspend fun close(): Unit = Unit
}

private class ExtractionRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class ExtractionPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class ExtractionApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class ExtractionSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class MemoryExtractionTest {

    @Test
    fun completedRunExtractsLongTermMemoryOnce() = runBlocking<Unit> {
        val memory = CountingMemoryAdapter()
        val runtime = DefaultAgentRuntime(
            modelGateway = ExtractionGateway(),
            toolRegistry = ExtractionRegistry(),
            policyEngine = ExtractionPolicy(),
            approvalService = ExtractionApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = ExtractionSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
        )
        val request = RunRequest(
            session = EXTRACTION_SESSION,
            input = InboundMessage(
                session = EXTRACTION_SESSION,
                messageId = "m1",
                text = "remember this",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val handle = runtime.run(request)
        val outcome = assertNotNull(handle.await() as? RunResult.Completed)
        assertEquals(EXTRACTION_REPLY, outcome.finalText)
        var polls = 0
        while (memory.extractions.get() < 1 && polls < EXTRACTION_POLL_LIMIT) {
            polls += 1
            yield()
        }
        assertEquals(1, memory.extractions.get())
        assertEquals(listOf(EXTRACTION_SESSION), memory.extractedSessions.toList())
    }
}
