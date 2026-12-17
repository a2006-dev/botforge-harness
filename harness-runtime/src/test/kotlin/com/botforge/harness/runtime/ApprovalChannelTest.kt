package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.ApprovalResult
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
import com.botforge.harness.core.PlatformRole
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.RunState
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SpillStore
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import com.botforge.harness.tools.DefaultApprovalService
import com.botforge.harness.tools.DefaultPolicyEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val APPROVAL_TOOL_NAME: String = "approval-probe"
private const val APPROVAL_TOOL_OUTPUT: String = "approval-tool-output"
private const val APPROVAL_FINAL_TEXT: String = "approval-done"
private const val APPROVAL_ID: String = "approval-1"
private const val APPROVAL_TIMEOUT_MS: Long = 10_000
private const val PENDING_POLL_LIMIT: Int = 100

private suspend fun awaitPending(service: DefaultApprovalService, approvalId: String): Boolean {
    repeat(PENDING_POLL_LIMIT) {
        if (service.isPending(approvalId)) return true
        yield()
    }
    return service.isPending(approvalId)
}

private class ApprovalGateway(
    private val turns: List<List<ModelStreamEvent>>,
) : ModelGateway {
    private val index = AtomicInteger(0)
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val next = index.getAndIncrement()
        val events = if (next < turns.size) turns[next] else emptyList()
        events.forEach { emit(it) }
    }
}

private class ApprovalMemory : MemoryAdapter {
    val toolMessages: MutableList<String> = mutableListOf()
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String) {
        toolMessages += result
    }
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class ApprovalRegistry(private val executors: List<ToolExecutor>) : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = executors.firstOrNull { it.spec.name == name }
    override fun list(): List<ToolSpec> = executors.map { it.spec }
}

private class ApprovalSpillStore : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

private class ApprovalTaskStore : TaskStore {
    private val records = ConcurrentHashMap<String, RunRecord>()
    override suspend fun create(run: RunRecord) {
        records[run.runId] = run
    }
    override suspend fun update(run: RunRecord) {
        records[run.runId] = run
    }
    override suspend fun get(runId: String): RunRecord? = records[runId]
    override suspend fun findIncomplete(): List<RunRecord> = emptyList()
    override suspend fun delete(runId: String) {
        records.remove(runId)
    }
}

private class ApprovalTool(private val toolName: String, private val output: String) : ToolExecutor {
    override val spec: ToolSpec = ToolSpec(
        name = toolName,
        description = "approval probe",
        parameters = JsonSchema.empty,
        effect = ToolEffect.WRITE,
        approval = ApprovalMode.INHERIT,
        tier = PrivilegeTier.NORMAL,
    )
    val executions: AtomicInteger = AtomicInteger(0)
    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        executions.incrementAndGet()
        emit(ToolResult.Success(call.callId, output))
    }
}

private fun approvalRunRequest(): RunRequest {
    val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-approval")
    return RunRequest(
        session = session,
        input = InboundMessage(
            session = session,
            messageId = "m1",
            text = "write something",
            sender = UserIdentity("admin-1", "Admin", roles = setOf(PlatformRole.ADMIN)),
        ),
    )
}

class ApprovalChannelTest {

    @Test
    fun approvalAskedIsResolvedByServiceAndToolExecutes() = runBlocking<Unit> {
        val approvalService = DefaultApprovalService(APPROVAL_TIMEOUT_MS)
        val executor = ApprovalTool(APPROVAL_TOOL_NAME, APPROVAL_TOOL_OUTPUT)
        val memory = ApprovalMemory()
        val store = ApprovalTaskStore()
        val runtime = DefaultAgentRuntime(
            modelGateway = ApprovalGateway(
                listOf(
                    listOf(
                        ModelStreamEvent.ToolCallComplete(ToolCall("c1", APPROVAL_TOOL_NAME)),
                        ModelStreamEvent.Done,
                    ),
                    listOf(ModelStreamEvent.TextDelta(APPROVAL_FINAL_TEXT), ModelStreamEvent.Done),
                )
            ),
            toolRegistry = ApprovalRegistry(listOf(executor)),
            policyEngine = DefaultPolicyEngine(),
            approvalService = approvalService,
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = ApprovalSpillStore(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            idFactory = { APPROVAL_ID },
            approvalTimeoutMs = APPROVAL_TIMEOUT_MS,
            scope = this,
            taskStore = store,
        )
        val handle = runtime.run(approvalRunRequest())
        val asked = mutableListOf<String>()
        val decided = mutableListOf<AgentEvent.ApprovalDecided>()
        val drained = CompletableDeferred<Unit>()
        var pendingSeen = false
        var stateDuringAsk: RunState? = null
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            runtime.observe(handle.runId).collect { event ->
                when (event) {
                    is AgentEvent.ApprovalAsked -> {
                        asked += event.approvalId
                        pendingSeen = awaitPending(approvalService, event.approvalId)
                        stateDuringAsk = store.get(handle.runId)?.state
                        if (pendingSeen) {
                            approvalService.complete(event.approvalId, ApprovalResult.AllowedOnce)
                        }
                    }
                    is AgentEvent.ApprovalDecided -> decided += event
                    is AgentEvent.RunFinished -> drained.complete(Unit)
                    else -> Unit
                }
            }
        }
        val outcome = handle.await()
        drained.await()
        collector.cancel()
        assertTrue(pendingSeen)
        assertEquals(listOf(APPROVAL_ID), asked)
        assertEquals(RunState.AWAITING_APPROVAL, stateDuringAsk)
        assertEquals(1, decided.size)
        assertEquals(APPROVAL_ID, decided[0].approvalId)
        assertEquals(APPROVAL_TOOL_NAME, decided[0].toolName)
        assertEquals(ApprovalResult.AllowedOnce, decided[0].outcome)
        assertEquals(1, executor.executions.get())
        assertEquals(listOf(APPROVAL_TOOL_OUTPUT), memory.toolMessages)
        val completed = assertNotNull(outcome as? RunResult.Completed)
        assertEquals(APPROVAL_FINAL_TEXT, completed.finalText)
        assertEquals(RunState.COMPLETED, store.get(handle.runId)?.state)
    }
}
