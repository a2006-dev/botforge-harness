package com.botforge.harness.runtime

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.EventJournal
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val JOURNAL_REPLY: String = "journal reply"

private class JournalGateway : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(JOURNAL_REPLY))
        emit(ModelStreamEvent.Done)
    }
}

private class JournalMemory : MemoryAdapter {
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

private class JournalRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class JournalPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class JournalApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class JournalSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class EventJournalWiringTest {

    @Test
    fun completedRunRecordsReplayableEnvelopes() = runBlocking<Unit> {
        val memory = JournalMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = JournalGateway(),
            toolRegistry = JournalRegistry(),
            policyEngine = JournalPolicy(),
            approvalService = JournalApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = JournalSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            eventJournal = EventJournal(),
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-event-journal")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "journal me",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val outcome = assertNotNull(runtime.run(request).await() as? RunResult.Completed)
        assertEquals(JOURNAL_REPLY, outcome.finalText)
        val sessionId = DefaultAgentRuntime.sessionIdOf(session)
        val envelopes = runtime.replayEvents(sessionId, 0)
        assertTrue(envelopes.isNotEmpty())
        val seqs = envelopes.map { it.seq }
        assertEquals(seqs.sorted(), seqs)
        assertEquals(seqs.size, seqs.toSet().size)
        val types = envelopes.map { it.type }
        assertTrue(types.contains("run.started"), "missing run.started in $types")
        assertTrue(types.contains("run.finished"), "missing run.finished in $types")
        val replayed = runtime.replayEvents(sessionId, 2)
        assertTrue(replayed.all { it.seq > 2L })
        assertEquals(runtime.lastEventSeq(sessionId), seqs.last())
    }
}
