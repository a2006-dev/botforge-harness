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
import com.botforge.harness.core.TurnState
import com.botforge.harness.core.UserIdentity
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val TURN_TOOL_NAME: String = "echo"
private const val TURN_FINAL_TEXT: String = "done"

private class TurnGateway : ModelGateway {

    private val index = AtomicInteger(0)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        if (index.getAndIncrement() == 0) {
            emit(
                ModelStreamEvent.ToolCallComplete(
                    ToolCall("c1", TURN_TOOL_NAME, JsonObject(mapOf("x" to JsonPrimitive(1)))),
                ),
            )
        } else {
            emit(ModelStreamEvent.TextDelta(TURN_FINAL_TEXT))
        }
        emit(ModelStreamEvent.Done)
    }
}

private class TurnMemory : MemoryAdapter {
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

private class TurnExecutor : ToolExecutor {

    override val spec: ToolSpec =
        ToolSpec(name = TURN_TOOL_NAME, description = "echo", parameters = JsonSchema.empty)

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(ToolResult.Success(call.callId, "ok"))
    }
}

private class TurnRegistry(private val executor: ToolExecutor) : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? =
        if (name == executor.spec.name) executor else null
    override fun list(): List<ToolSpec> = listOf(executor.spec)
}

private class TurnPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class TurnApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class TurnSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

private fun containsSubsequence(actual: List<TurnState>, expected: List<TurnState>): Boolean {
    var index = 0
    for (state in actual) {
        if (index < expected.size && state == expected[index]) index += 1
    }
    return index == expected.size
}

class TurnStateMachineTest {

    @Test
    fun stateChangedFollowsPlannedToolTurnSequence() = runBlocking<Unit> {
        val memory = TurnMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = TurnGateway(),
            toolRegistry = TurnRegistry(TurnExecutor()),
            policyEngine = TurnPolicy(),
            approvalService = TurnApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = TurnSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-turn-state")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "call the echo tool",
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
        assertEquals(TURN_FINAL_TEXT, assertNotNull(outcome as? RunResult.Completed).finalText)
        val states = events.filterIsInstance<AgentEvent.StateChanged>().map { it.state }
        assertTrue(
            containsSubsequence(
                states,
                listOf(
                    TurnState.PLANNING,
                    TurnState.THINKING,
                    TurnState.TOOL_CALLING,
                    TurnState.THINKING,
                    TurnState.COMPLETED,
                ),
            ),
            "unexpected state sequence: $states",
        )
        assertEquals(TurnState.COMPLETED, states.lastOrNull())
    }
}
