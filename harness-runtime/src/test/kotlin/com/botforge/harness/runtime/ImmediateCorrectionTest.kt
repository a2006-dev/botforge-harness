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
import com.botforge.harness.core.Validation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val CORRECTION_TEXT: String = "你刚才没有给出任何内容，请重试或用工具。"

private class CorrectionGateway(
    private val turns: List<List<ModelStreamEvent>>,
) : ModelGateway {
    private val index = AtomicInteger(0)
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val next = index.getAndIncrement()
        val events = if (next < turns.size) turns[next] else emptyList()
        events.forEach { emit(it) }
    }
}

private class RecordingMemory : MemoryAdapter {
    val userMessages: MutableList<String> = mutableListOf()
    val toolMessages: MutableList<String> = mutableListOf()
    val requests: MutableList<ContextRequest> = mutableListOf()
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String) {
        userMessages += text
    }
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String) {
        toolMessages += result
    }
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        requests += request
        return ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    }
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class ScriptedRegistry(private val executors: List<ToolExecutor>) : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = executors.firstOrNull { it.spec.name == name }
    override fun list(): List<ToolSpec> = executors.map { it.spec }
}

private class AllowPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class NoApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class NoSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

private class InvalidArgsExecutor(private val toolName: String) : ToolExecutor {
    override val spec: ToolSpec = ToolSpec(name = toolName, description = "tool", parameters = JsonSchema.empty)
    var executions: Int = 0
    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        executions += 1
        emit(ToolResult.Success(call.callId, "executed"))
    }
    override fun validate(call: ToolCall): Validation = Validation.invalid("bad")
}

private class CountingExecutor(private val toolName: String, private val output: String) : ToolExecutor {
    override val spec: ToolSpec = ToolSpec(name = toolName, description = "tool", parameters = JsonSchema.empty)
    var executions: Int = 0
    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        executions += 1
        emit(ToolResult.Success(call.callId, output))
    }
}

private fun buildRuntime(
    gateway: ModelGateway,
    memory: RecordingMemory,
    registry: ToolRegistry,
    scope: CoroutineScope,
): DefaultAgentRuntime = DefaultAgentRuntime(
    modelGateway = gateway,
    toolRegistry = registry,
    policyEngine = AllowPolicy(),
    approvalService = NoApproval(),
    memoryAdapter = memory,
    contextManager = DefaultContextManager(memory),
    systemPromptBuilder = DefaultSystemPromptBuilder(),
    tokenMeter = DefaultTokenMeter(),
    resultPruner = DefaultToolResultPruner(),
    spillStore = NoSpill(),
    sessionQueue = DefaultSessionQueue(),
    sessionManager = DefaultSessionManager(),
    scope = scope,
)

private fun singleRequest(): RunRequest {
    val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")
    return RunRequest(
        session = session,
        input = InboundMessage(
            session = session,
            messageId = "m1",
            text = "hi",
            sender = UserIdentity("u1", "Alice"),
        ),
    )
}

class ImmediateCorrectionTest {

    @Test
    fun blankReplyThenTextRecordsCorrectionMessage() = runBlocking<Unit> {
        val memory = RecordingMemory()
        val gateway = CorrectionGateway(
            listOf(
                listOf(ModelStreamEvent.Done),
                listOf(ModelStreamEvent.TextDelta("ok"), ModelStreamEvent.Done),
            ),
        )
        val runtime = buildRuntime(gateway, memory, ScriptedRegistry(emptyList()), this)
        val outcome = runtime.run(singleRequest()).await()
        assertEquals("ok", (outcome as RunResult.Completed).finalText)
        assertEquals(listOf("hi", CORRECTION_TEXT), memory.userMessages)
    }

    @Test
    fun correctionTurnUsesCorrectionMessageIdAsCurrent() = runBlocking<Unit> {
        val memory = RecordingMemory()
        val gateway = CorrectionGateway(
            listOf(
                listOf(ModelStreamEvent.Done),
                listOf(ModelStreamEvent.TextDelta("ok"), ModelStreamEvent.Done),
            ),
        )
        val runtime = buildRuntime(gateway, memory, ScriptedRegistry(emptyList()), this)
        val outcome = runtime.run(singleRequest()).await()
        assertEquals("ok", (outcome as RunResult.Completed).finalText)
        assertEquals(2, memory.requests.size)
        assertEquals("m1", memory.requests[0].currentUserMessageId)
        val second = memory.requests[1]
        assertEquals(CORRECTION_TEXT, second.currentUserMessage)
        assertTrue(second.currentUserMessageId != null && second.currentUserMessageId != "m1")
    }

    @Test
    fun threeBlankRepliesFail() = runBlocking<Unit> {
        val memory = RecordingMemory()
        val gateway = CorrectionGateway(
            listOf(
                listOf(ModelStreamEvent.Done),
                listOf(ModelStreamEvent.Done),
                listOf(ModelStreamEvent.Done),
            ),
        )
        val runtime = buildRuntime(gateway, memory, ScriptedRegistry(emptyList()), this)
        val outcome = runtime.run(singleRequest()).await()
        val failed = assertNotNull(outcome as? RunResult.Failed)
        assertTrue(failed.error is IllegalStateException)
    }

    @Test
    fun invalidToolArgumentsAreNotExecuted() = runBlocking<Unit> {
        val memory = RecordingMemory()
        val executor = InvalidArgsExecutor("tool-x")
        val gateway = CorrectionGateway(
            listOf(
                listOf(
                    ModelStreamEvent.ToolCallComplete(ToolCall("c1", "tool-x")),
                    ModelStreamEvent.Done,
                ),
                listOf(ModelStreamEvent.TextDelta("done"), ModelStreamEvent.Done),
            ),
        )
        val runtime = buildRuntime(gateway, memory, ScriptedRegistry(listOf(executor)), this)
        val outcome = runtime.run(singleRequest()).await()
        assertEquals("done", (outcome as RunResult.Completed).finalText)
        assertEquals(0, executor.executions)
        assertTrue(memory.toolMessages.any { it.contains("参数错误: bad") })
    }

    @Test
    fun duplicateCallInSameTurnIsNotExecutedTwice() = runBlocking<Unit> {
        val memory = RecordingMemory()
        val executor = CountingExecutor("tool-x", "tool-output")
        val gateway = CorrectionGateway(
            listOf(
                listOf(
                    ModelStreamEvent.ToolCallComplete(ToolCall("c1", "tool-x")),
                    ModelStreamEvent.ToolCallComplete(ToolCall("c1", "tool-x")),
                    ModelStreamEvent.Done,
                ),
                listOf(ModelStreamEvent.TextDelta("done"), ModelStreamEvent.Done),
            ),
        )
        val runtime = buildRuntime(gateway, memory, ScriptedRegistry(listOf(executor)), this)
        val outcome = runtime.run(singleRequest()).await()
        assertEquals("done", (outcome as RunResult.Completed).finalText)
        assertEquals(1, executor.executions)
        assertEquals(2, memory.toolMessages.size)
        assertEquals("tool-output", memory.toolMessages[0])
        assertTrue(memory.toolMessages[1].startsWith("error: 同一个 callId 已经执行过，结果是: tool-output"))
    }

    @Test
    fun identicalArgumentsWithDifferentCallIdsAreBothExecuted() = runBlocking<Unit> {
        val memory = RecordingMemory()
        val executor = CountingExecutor("tool-x", "tool-output")
        val gateway = CorrectionGateway(
            listOf(
                listOf(
                    ModelStreamEvent.ToolCallComplete(ToolCall("c1", "tool-x")),
                    ModelStreamEvent.ToolCallComplete(ToolCall("c2", "tool-x")),
                    ModelStreamEvent.Done,
                ),
                listOf(ModelStreamEvent.TextDelta("done"), ModelStreamEvent.Done),
            ),
        )
        val runtime = buildRuntime(gateway, memory, ScriptedRegistry(listOf(executor)), this)
        val outcome = runtime.run(singleRequest()).await()
        assertEquals("done", (outcome as RunResult.Completed).finalText)
        assertEquals(2, executor.executions)
        assertEquals(listOf("tool-output", "tool-output"), memory.toolMessages)
    }
}
