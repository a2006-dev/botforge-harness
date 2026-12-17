package com.botforge.harness.runtime

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.SessionKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

private const val COMPACTION_PROBE_FIRST_PROMPT: String = "probe-first-prompt"
private const val COMPACTION_PROBE_SECOND_PROMPT: String = "probe-second-prompt"
private val COMPACTION_PROBE_SESSION = SessionKey("qq", "bot-probe", ChatType.PRIVATE, "chat-probe")

private class CompactionProbeMemory(
    private val firstResult: ContextResult,
    private val secondResult: ContextResult,
    private val compactFailure: Throwable?,
) : MemoryAdapter {

    var buildCount: Int = 0
    var compactCount: Int = 0

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun close(): Unit = Unit

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        buildCount += 1
        return if (buildCount == 1) firstResult else secondResult
    }

    override suspend fun compact(session: SessionKey): CompactionResult {
        compactCount += 1
        val failure = compactFailure
        if (failure != null) throw failure
        return CompactionResult(session = session, compacted = true)
    }
}

private fun compactionProbeRequest(): ContextRequest =
    ContextRequest(session = COMPACTION_PROBE_SESSION, currentUserMessage = "hi", systemPrompt = "sys")

class ContextCompactionTriggerTest {

    @Test
    fun compactionRunsOnceAndContextIsRebuiltFromSecondRead() = runBlocking<Unit> {
        val memory = CompactionProbeMemory(
            firstResult = ContextResult(
                renderedPrompt = COMPACTION_PROBE_FIRST_PROMPT,
                contextUsage = 0.72,
                compactionTriggered = true,
            ),
            secondResult = ContextResult(
                renderedPrompt = COMPACTION_PROBE_SECOND_PROMPT,
                contextUsage = 0.31,
                compactionTriggered = false,
            ),
            compactFailure = null,
        )
        val outcome = DefaultContextManager(memory).build(compactionProbeRequest())
        assertEquals(1, memory.compactCount)
        assertEquals(2, memory.buildCount)
        assertEquals(COMPACTION_PROBE_SECOND_PROMPT, outcome.result.renderedPrompt)
    }

    @Test
    fun compactionIsSkippedWhenNotTriggered() = runBlocking<Unit> {
        val memory = CompactionProbeMemory(
            firstResult = ContextResult(
                renderedPrompt = COMPACTION_PROBE_FIRST_PROMPT,
                contextUsage = 0.25,
                compactionTriggered = false,
            ),
            secondResult = ContextResult(
                renderedPrompt = COMPACTION_PROBE_SECOND_PROMPT,
                contextUsage = 0.25,
                compactionTriggered = false,
            ),
            compactFailure = null,
        )
        DefaultContextManager(memory).build(compactionProbeRequest())
        assertEquals(0, memory.compactCount)
        assertEquals(1, memory.buildCount)
    }

    @Test
    fun failingCompactionFallsBackToFirstResult() = runBlocking<Unit> {
        val memory = CompactionProbeMemory(
            firstResult = ContextResult(
                renderedPrompt = COMPACTION_PROBE_FIRST_PROMPT,
                contextUsage = 0.72,
                compactionTriggered = true,
            ),
            secondResult = ContextResult(
                renderedPrompt = COMPACTION_PROBE_SECOND_PROMPT,
                contextUsage = 0.31,
                compactionTriggered = false,
            ),
            compactFailure = IllegalStateException("probe compaction failure"),
        )
        val outcome = DefaultContextManager(memory).build(compactionProbeRequest())
        assertEquals(COMPACTION_PROBE_FIRST_PROMPT, outcome.result.renderedPrompt)
        assertEquals(1, memory.buildCount)
    }
}
