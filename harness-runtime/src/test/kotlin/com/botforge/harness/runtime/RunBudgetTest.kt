package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.EventJournal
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
import com.botforge.harness.core.toAgentEvent
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val BUDGET_TOOL_NAME: String = "echo"
private const val BUDGET_CALL_ID: String = "c1"
private const val BUDGET_USAGE_INPUT_TOKENS: Int = 10
private const val BUDGET_USAGE_OUTPUT_TOKENS: Int = 50
private val BUDGET_ARGS: JsonObject = JsonObject(mapOf("x" to JsonPrimitive(1)))

private class BudgetGateway(private val replies: List<List<ModelStreamEvent>>) : ModelGateway {

    private val index = AtomicInteger(0)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val next = replies[index.getAndIncrement().coerceAtMost(replies.size - 1)]
        for (event in next) emit(event)
        emit(ModelStreamEvent.Done)
    }
}

private class BudgetMemory(private val prompt: String = "context") : MemoryAdapter {
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = prompt, contextUsage = 0.0)
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class BudgetExecutor : ToolExecutor {

    override val spec: ToolSpec =
        ToolSpec(name = BUDGET_TOOL_NAME, description = "echo", parameters = JsonSchema.empty)

    val executions: AtomicInteger = AtomicInteger(0)

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        executions.incrementAndGet()
        emit(ToolResult.Success(call.callId, "ok"))
    }
}

private class BudgetRegistry(private val executor: ToolExecutor) : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? =
        if (name == executor.spec.name) executor else null
    override fun list(): List<ToolSpec> = listOf(executor.spec)
}

private class BudgetPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class BudgetApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class BudgetSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

private fun budgetUsage(): ModelStreamEvent =
    ModelStreamEvent.Usage(BUDGET_USAGE_INPUT_TOKENS, BUDGET_USAGE_OUTPUT_TOKENS)

private fun budgetToolCall(): ModelStreamEvent =
    ModelStreamEvent.ToolCallComplete(ToolCall(BUDGET_CALL_ID, BUDGET_TOOL_NAME, BUDGET_ARGS))

private fun budgetSession(suffix: String): SessionKey =
    SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-budget-$suffix")

private fun budgetRequest(session: SessionKey, text: String): RunRequest = RunRequest(
    session = session,
    input = InboundMessage(
        session = session,
        messageId = "m1",
        text = text,
        sender = UserIdentity("u1", "Alice"),
    ),
)

class RunBudgetTest {

    @Test
    fun outputBudgetStopsAfterFirstTurn() = runBlocking<Unit> {
        val memory = BudgetMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = BudgetGateway(
                listOf(
                    listOf(budgetUsage(), ModelStreamEvent.TextDelta("x"), budgetToolCall()),
                ),
            ),
            toolRegistry = BudgetRegistry(BudgetExecutor()),
            policyEngine = BudgetPolicy(),
            approvalService = BudgetApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = BudgetSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            maxOutputTokensPerRun = 5,
        )
        val session = budgetSession("output")
        val outcome = runtime.run(budgetRequest(session, "call the echo tool")).await()
        val completed = assertNotNull(outcome as? RunResult.Completed)
        assertTrue(completed.finalText.contains("x"))
        assertTrue(completed.finalText.contains("output token budget exceeded"), "unexpected text: ${completed.finalText}")
    }

    @Test
    fun outputBudgetWarningFiresAtEightyPercent() = runBlocking<Unit> {
        val memory = BudgetMemory()
        val journal = EventJournal()
        val runtime = DefaultAgentRuntime(
            modelGateway = BudgetGateway(
                listOf(
                    listOf(budgetUsage(), ModelStreamEvent.TextDelta("x"), budgetToolCall()),
                    listOf(budgetUsage(), ModelStreamEvent.TextDelta("done")),
                ),
            ),
            toolRegistry = BudgetRegistry(BudgetExecutor()),
            policyEngine = BudgetPolicy(),
            approvalService = BudgetApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = BudgetSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            eventJournal = journal,
            maxOutputTokensPerRun = 60,
        )
        val session = budgetSession("warning")
        val handle = runtime.run(budgetRequest(session, "call the echo tool"))
        val outcome = handle.await()
        assertNotNull(outcome as? RunResult.Completed)
        val warnings = runtime.replayEvents(DefaultAgentRuntime.sessionIdOf(session), 0L)
            .mapNotNull { it.toAgentEvent() }
            .filterIsInstance<AgentEvent.BudgetWarning>()
            .filter { it.kind == "output_tokens" }
        assertEquals(1, warnings.size)
        assertEquals(50L, warnings.first().used)
        assertEquals(60L, warnings.first().limit)
    }

    @Test
    fun costBudgetCheckPassesWhenCostFormulaIsZero() = runBlocking<Unit> {
        val memory = BudgetMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = BudgetGateway(
                listOf(
                    listOf(budgetUsage(), budgetToolCall()),
                    listOf(budgetUsage(), ModelStreamEvent.TextDelta("done")),
                ),
            ),
            toolRegistry = BudgetRegistry(BudgetExecutor()),
            policyEngine = BudgetPolicy(),
            approvalService = BudgetApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = BudgetSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            maxCostUsdPerRun = 1.0,
        )
        val session = budgetSession("cost")
        val outcome = runtime.run(budgetRequest(session, "call the echo tool")).await()
        val completed = assertNotNull(outcome as? RunResult.Completed)
        assertEquals("done", completed.finalText)
    }

    @Test
    fun inputBudgetRejectsOversizedPrompt() = runBlocking<Unit> {
        val memory = BudgetMemory(prompt = "ctx")
        val runtime = DefaultAgentRuntime(
            modelGateway = BudgetGateway(listOf(listOf(ModelStreamEvent.TextDelta("unused")))),
            toolRegistry = BudgetRegistry(BudgetExecutor()),
            policyEngine = BudgetPolicy(),
            approvalService = BudgetApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = BudgetSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            maxInputTokensPerRun = 1,
        )
        val session = budgetSession("input")
        val outcome = runtime.run(budgetRequest(session, "hello")).await()
        val failed = outcome as RunResult.Failed
        val message = assertNotNull(failed.error.message)
        assertTrue(message.contains("input token budget exceeded"), "unexpected message: $message")
    }

    @Test
    fun zeroBudgetsLeaveRunUnlimited() = runBlocking<Unit> {
        val memory = BudgetMemory()
        val executor = BudgetExecutor()
        val runtime = DefaultAgentRuntime(
            modelGateway = BudgetGateway(
                listOf(
                    listOf(budgetUsage(), budgetToolCall()),
                    listOf(budgetUsage(), ModelStreamEvent.TextDelta("done")),
                ),
            ),
            toolRegistry = BudgetRegistry(executor),
            policyEngine = BudgetPolicy(),
            approvalService = BudgetApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = BudgetSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
        )
        val session = budgetSession("unlimited")
        val outcome = runtime.run(budgetRequest(session, "call the echo tool")).await()
        val completed = assertNotNull(outcome as? RunResult.Completed)
        assertEquals("done", completed.finalText)
        assertEquals(1, executor.executions.get())
    }
}
