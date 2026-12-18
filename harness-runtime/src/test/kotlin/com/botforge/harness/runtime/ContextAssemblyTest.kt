package com.botforge.harness.runtime

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.ContextStatus
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val CONTEXT_SESSION = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")
private val OTHER_SESSION = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-2")

private class ScriptedContextMemory(private val result: ContextResult) : MemoryAdapter {

    var lastRequest: ContextRequest? = null

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun close(): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        lastRequest = request
        return result
    }
}

private fun contextRequest(): ContextRequest =
    ContextRequest(session = CONTEXT_SESSION, currentUserMessage = "hi", systemPrompt = "sys")

private fun runRequest(runId: String): RunRequest = RunRequest(
    session = CONTEXT_SESSION,
    input = InboundMessage(CONTEXT_SESSION, "m-$runId", "hi", UserIdentity("u1", "Alice")),
    runId = runId,
)

class ContextAssemblyTest {

    @Test
    fun buildDelegatesToAdapterAndAcceptsOkResult() = runBlocking<Unit> {
        val memory = ScriptedContextMemory(ContextResult(renderedPrompt = "prompt", contextUsage = 0.25))
        val manager = DefaultContextManager(memory)
        assertEquals("prompt", manager.buildContext(contextRequest()).renderedPrompt)
        val outcome = manager.build(contextRequest())
        assertEquals(contextRequest(), memory.lastRequest)
        assertTrue(outcome.accepted)
        assertFalse(outcome.rebuildSystemPrompt || outcome.remeasureTokens)
        assertNull(outcome.rejectionReason)
        assertFalse(manager.consumeRebuildRequired(CONTEXT_SESSION))
    }

    @Test
    fun compactionFlagsRebuildAndRemeasure() = runBlocking<Unit> {
        val result = ContextResult(
            renderedPrompt = "p",
            contextUsage = 0.5,
            compactionTriggered = true,
            compactionApplied = true,
        )
        val manager = DefaultContextManager(ScriptedContextMemory(result))
        val outcome = manager.build(contextRequest())
        assertTrue(outcome.accepted && outcome.rebuildSystemPrompt && outcome.remeasureTokens)
        assertTrue(manager.rebuildRequired(CONTEXT_SESSION))
        assertFalse(manager.rebuildRequired(OTHER_SESSION))
        assertTrue(manager.consumeRebuildRequired(CONTEXT_SESSION))
        assertFalse(manager.consumeRebuildRequired(CONTEXT_SESSION))
    }

    @Test
    fun insufficientBudgetRejectsWithUsagePercent() = runBlocking<Unit> {
        val result = ContextResult(renderedPrompt = "p", contextUsage = 0.5, status = ContextStatus.BUDGET_INSUFFICIENT)
        val manager = DefaultContextManager(ScriptedContextMemory(result))
        val outcome = manager.build(contextRequest())
        assertFalse(outcome.accepted || outcome.rebuildSystemPrompt)
        assertTrue(outcome.remeasureTokens)
        assertEquals("上下文预算不足，本次请求被拒绝（当前用量约 50%）", outcome.rejectionReason)
    }
}

class InMemoryMemoryAdapterRoundTripTest {

    @Test
    fun appendedMessagesAreRenderedInOrderAndScopedToSession() = runBlocking<Unit> {
        val adapter = InMemoryMemoryAdapter()
        adapter.appendUserMessage(CONTEXT_SESSION, "hi", "m1")
        adapter.appendAssistantMessage(CONTEXT_SESSION, "hello", "m2")
        adapter.appendToolMessage(CONTEXT_SESSION, "c1", "tool-output")
        val context = adapter.buildContext(CONTEXT_SESSION, ContextRequest(CONTEXT_SESSION, "next", "sys"))
        assertEquals("sys\n\nuser: hi\n\nassistant: hello\n\ntool: tool-output", context.renderedPrompt)
        assertEquals(0.0, context.contextUsage)
        assertEquals(
            "sys",
            adapter.buildContext(OTHER_SESSION, ContextRequest(OTHER_SESSION, "next", "sys")).renderedPrompt,
        )
        assertEquals(
            "",
            adapter.buildContext(OTHER_SESSION, ContextRequest(OTHER_SESSION, "next", "  ")).renderedPrompt,
        )
    }
}

class InMemoryCompactionInlineTest {

    @Test
    fun buildContextCompactsStoredEntriesInlineWhenTriggered() = runBlocking<Unit> {
        val adapter = InMemoryMemoryAdapter()
        for (index in 0..9) {
            adapter.appendUserMessage(CONTEXT_SESSION, "m$index", "id-$index")
        }
        val result = adapter.buildContext(
            CONTEXT_SESSION,
            ContextRequest(CONTEXT_SESSION, "next", "sys", modelContextWindow = 20),
        )
        assertTrue(result.compactionTriggered)
        assertTrue(result.compactionApplied)
        assertTrue(result.renderedPrompt.contains("compacted messages: 2"))
        assertFalse(result.renderedPrompt.contains("user: m0"))
        assertTrue(result.renderedPrompt.contains("user: m9"))
    }
}

class SessionQueueEnqueueTest {

    @Test
    fun enqueueEvictsOldestRequestWhenFullAndPollDrainsQueue() = runBlocking<Unit> {
        val queue = DefaultSessionQueue(maxDepth = 2)
        assertEquals(0, queue.depth(CONTEXT_SESSION))
        assertNull(queue.poll(CONTEXT_SESSION))
        val first = queue.enqueue(CONTEXT_SESSION, runRequest("r1"))
        assertEquals(1, first.position)
        assertEquals(2, queue.enqueue(CONTEXT_SESSION, runRequest("r2")).position)
        val third = queue.enqueue(CONTEXT_SESSION, runRequest("r3"))
        assertEquals("r3", third.id)
        assertEquals(2, third.position)
        assertFalse(third.dropped)
        assertTrue(queue.wasDropped(CONTEXT_SESSION, "r1"))
        assertEquals("前面还有 2 条在排队，已丢弃最早的一条请求", queue.droppedReason(CONTEXT_SESSION, "r1"))
        assertFalse(queue.wasDropped(CONTEXT_SESSION, "r3"))
        assertEquals("r2", queue.poll(CONTEXT_SESSION)?.id)
        assertEquals(1, queue.depth(CONTEXT_SESSION))
        assertTrue(queue.discard(CONTEXT_SESSION, "r3"))
        assertFalse(queue.discard(CONTEXT_SESSION, "r3"))
        assertNull(queue.poll(CONTEXT_SESSION))
    }
}
