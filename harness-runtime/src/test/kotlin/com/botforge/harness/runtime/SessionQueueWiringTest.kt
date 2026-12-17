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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val QUEUE_TEST_REPLY: String = "queued reply"
private const val QUEUE_WAIT_STEPS: Int = 20

private val QUEUE_SESSION: SessionKey = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-queue")

private class QueueGateway(
    private val reply: String,
    private val gate: CompletableDeferred<Unit>,
) : ModelGateway {
    private val calls = AtomicInteger(0)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        if (calls.incrementAndGet() == 1) gate.await()
        emit(ModelStreamEvent.TextDelta(reply))
        emit(ModelStreamEvent.Done)
    }
}

private class QueueMemory : MemoryAdapter {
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

private class QueueRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class QueuePolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class QueueApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class QueueSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

private fun queueRuntime(
    gateway: ModelGateway,
    scope: CoroutineScope,
    maxDepth: Int = MAX_QUEUE_DEPTH,
): DefaultAgentRuntime {
    val memory = QueueMemory()
    return DefaultAgentRuntime(
        modelGateway = gateway,
        toolRegistry = QueueRegistry(),
        policyEngine = QueuePolicy(),
        approvalService = QueueApproval(),
        memoryAdapter = memory,
        contextManager = DefaultContextManager(memory),
        systemPromptBuilder = DefaultSystemPromptBuilder(),
        tokenMeter = DefaultTokenMeter(),
        resultPruner = DefaultToolResultPruner(),
        spillStore = QueueSpill(),
        sessionQueue = DefaultSessionQueue(maxDepth),
        sessionManager = DefaultSessionManager(),
        scope = scope,
    )
}

private fun queueRequest(session: SessionKey, messageId: String): RunRequest = RunRequest(
    session = session,
    input = InboundMessage(
        session = session,
        messageId = messageId,
        text = "queued",
        sender = UserIdentity("queue-user", "Queue"),
    ),
)

private suspend fun collectQueueEvents(
    runtime: DefaultAgentRuntime,
    runId: String,
    order: MutableList<String>,
) {
    runtime.observe(runId).collect { event ->
        when (event) {
            is AgentEvent.RunStarted -> order.add("started:$runId")
            is AgentEvent.RunFinished -> order.add("finished:$runId")
            else -> Unit
        }
    }
}

class SessionQueueWiringTest {

    @Test
    fun sameSessionRunsAreSerializedInEnqueueOrder() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val runtime = queueRuntime(QueueGateway(QUEUE_TEST_REPLY, gate), this)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val first = runtime.run(queueRequest(QUEUE_SESSION, "q1"))
        val second = runtime.run(queueRequest(QUEUE_SESSION, "q2"))
        val collectors = listOf(
            launch(start = CoroutineStart.UNDISPATCHED) { collectQueueEvents(runtime, first.runId, order) },
            launch(start = CoroutineStart.UNDISPATCHED) { collectQueueEvents(runtime, second.runId, order) },
        )
        repeat(QUEUE_WAIT_STEPS) { yield() }
        assertEquals(listOf("started:${first.runId}"), order.toList())
        gate.complete(Unit)
        val firstOutcome = assertNotNull(first.await() as? RunResult.Completed)
        assertEquals(QUEUE_TEST_REPLY, firstOutcome.finalText)
        val secondOutcome = assertNotNull(second.await() as? RunResult.Completed)
        assertEquals(QUEUE_TEST_REPLY, secondOutcome.finalText)
        repeat(QUEUE_WAIT_STEPS) { yield() }
        collectors.forEach { it.cancel() }
        assertEquals(
            listOf(
                "started:${first.runId}",
                "finished:${first.runId}",
                "started:${second.runId}",
                "finished:${second.runId}",
            ),
            order.toList(),
        )
    }

    @Test
    fun queuedRunEvictedByOverflowIsCancelledWithReason() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val runtime = queueRuntime(QueueGateway(QUEUE_TEST_REPLY, gate), this, maxDepth = 2)
        val first = runtime.run(queueRequest(QUEUE_SESSION, "q1"))
        val second = runtime.run(queueRequest(QUEUE_SESSION, "q2"))
        repeat(QUEUE_WAIT_STEPS) { yield() }
        val third = runtime.run(queueRequest(QUEUE_SESSION, "q3"))
        val evicted = assertNotNull(second.await() as? RunResult.Cancelled)
        assertTrue(evicted.reason.isNotBlank())
        gate.complete(Unit)
        assertNotNull(first.await() as? RunResult.Completed)
        assertNotNull(third.await() as? RunResult.Completed)
    }

    @Test
    fun runsOfDifferentSessionsDoNotQueueBehindEachOther() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val runtime = queueRuntime(QueueGateway(QUEUE_TEST_REPLY, gate), this)
        val blocked = runtime.run(queueRequest(QUEUE_SESSION, "q1"))
        repeat(QUEUE_WAIT_STEPS) { yield() }
        val other = QUEUE_SESSION.copy(chatId = "chat-queue-other")
        val independent = runtime.run(queueRequest(other, "q2"))
        val independentOutcome = assertNotNull(independent.await() as? RunResult.Completed)
        assertEquals(QUEUE_TEST_REPLY, independentOutcome.finalText)
        assertFalse(blocked.job.isCompleted)
        gate.complete(Unit)
        assertNotNull(blocked.await() as? RunResult.Completed)
    }
}
