package com.botforge.harness.runtime

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.InMemoryToolExecutionLedger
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
import com.botforge.harness.core.ToolExecutionLedger
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolLedgerEntry
import com.botforge.harness.core.ToolLedgerState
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

private const val LEDGER_RUN_ID: String = "run-ledger"
private const val LEDGER_EXECUTED_CALL_ID: String = "call-executed"
private const val LEDGER_STALE_CALL_ID: String = "call-stale"
private const val LEDGER_TOOL_NAME: String = "ledger-tool"
private const val LEDGER_TOOL_OUTPUT: String = "ledger-output"

private class LedgerGateway : ModelGateway {

    private val index = AtomicInteger(0)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        if (index.getAndIncrement() == 0) {
            emit(ModelStreamEvent.ToolCallComplete(ToolCall(LEDGER_EXECUTED_CALL_ID, LEDGER_TOOL_NAME)))
        } else {
            emit(ModelStreamEvent.TextDelta("done"))
        }
        emit(ModelStreamEvent.Done)
    }
}

private class LedgerMemory : MemoryAdapter {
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

private class LedgerExecutor(private val invocations: MutableList<String>) : ToolExecutor {

    override val spec: ToolSpec =
        ToolSpec(name = LEDGER_TOOL_NAME, description = "ledger tool", parameters = JsonSchema.empty)

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        invocations += call.callId
        emit(ToolResult.Success(call.callId, LEDGER_TOOL_OUTPUT))
    }
}

private class LedgerRegistry(private val executor: ToolExecutor) : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? =
        if (name == executor.spec.name) executor else null
    override fun list(): List<ToolSpec> = listOf(executor.spec)
}

private class LedgerPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class LedgerApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class LedgerSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

private class RecordingLedger(
    private val delegate: InMemoryToolExecutionLedger,
) : ToolExecutionLedger {

    val written: MutableList<ToolLedgerEntry> = mutableListOf()

    override suspend fun record(entry: ToolLedgerEntry) {
        written += entry
        delegate.record(entry)
    }

    override suspend fun findByRun(runId: String): List<ToolLedgerEntry> = delegate.findByRun(runId)

    override suspend fun findByCall(runId: String, callId: String): ToolLedgerEntry? =
        delegate.findByCall(runId, callId)

    override suspend fun markStaleAsUnknown(): Int = delegate.markStaleAsUnknown()
}

class ToolLedgerTest {

    @Test
    fun executingAndSucceededRecordedAndStaleEntryBecomesUnknown() = runBlocking<Unit> {
        val invocations = mutableListOf<String>()
        val store = InMemoryToolExecutionLedger(clock = { 1_000L })
        val ledger = RecordingLedger(store)
        val memory = LedgerMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = LedgerGateway(),
            toolRegistry = LedgerRegistry(LedgerExecutor(invocations)),
            policyEngine = LedgerPolicy(),
            approvalService = LedgerApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = LedgerSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            clock = { 1_000L },
            toolLedger = ledger,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-ledger")
        val outcome = runtime.run(
            RunRequest(
                session = session,
                input = InboundMessage(
                    session = session,
                    messageId = "m1",
                    text = "run the tool",
                    sender = UserIdentity("u1", "Alice"),
                ),
                runId = LEDGER_RUN_ID,
            ),
        ).await()
        assertEquals("done", assertNotNull(outcome as? RunResult.Completed).finalText)
        assertEquals(listOf(LEDGER_EXECUTED_CALL_ID), invocations)

        val executedStates = ledger.written
            .filter { it.callId == LEDGER_EXECUTED_CALL_ID }
            .map { it.state }
        assertEquals(
            listOf(ToolLedgerState.EXECUTING, ToolLedgerState.SUCCEEDED),
            executedStates,
        )
        assertEquals(
            ToolLedgerState.SUCCEEDED,
            assertNotNull(ledger.findByCall(LEDGER_RUN_ID, LEDGER_EXECUTED_CALL_ID)).state,
        )

        ledger.record(
            ToolLedgerEntry(
                runId = LEDGER_RUN_ID,
                callId = LEDGER_STALE_CALL_ID,
                toolName = LEDGER_TOOL_NAME,
                state = ToolLedgerState.EXECUTING,
                updatedAt = 1_000L,
                resultSummary = null,
            ),
        )
        assertEquals(1, ledger.markStaleAsUnknown())
        assertEquals(
            ToolLedgerState.UNKNOWN,
            assertNotNull(ledger.findByCall(LEDGER_RUN_ID, LEDGER_STALE_CALL_ID)).state,
        )
        assertEquals(
            ToolLedgerState.SUCCEEDED,
            assertNotNull(ledger.findByCall(LEDGER_RUN_ID, LEDGER_EXECUTED_CALL_ID)).state,
        )
    }
}
