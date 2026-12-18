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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val COMPACTION_PROBE_SESSION = SessionKey("qq", "bot-probe", ChatType.PRIVATE, "chat-probe")

private class CompactionProbeMemory(private val result: ContextResult) : MemoryAdapter {

    var buildCount: Int = 0
    var compactCount: Int = 0

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun close(): Unit = Unit

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        buildCount += 1
        return result
    }

    override suspend fun compact(session: SessionKey): CompactionResult {
        compactCount += 1
        return CompactionResult(session = session, compacted = true)
    }
}

private fun compactionProbeRequest(): ContextRequest =
    ContextRequest(session = COMPACTION_PROBE_SESSION, currentUserMessage = "hi", systemPrompt = "sys")

class ContextCompactionTriggerTest {

    @Test
    fun compactionAppliedMarksRebuildWithoutCallingCompact() = runBlocking<Unit> {
        val memory = CompactionProbeMemory(
            ContextResult(
                renderedPrompt = "probe-prompt",
                contextUsage = 0.72,
                compactionTriggered = true,
                compactionApplied = true,
            ),
        )
        val manager = DefaultContextManager(memory)
        val outcome = manager.build(compactionProbeRequest())
        assertTrue(outcome.accepted)
        assertTrue(outcome.rebuildSystemPrompt)
        assertTrue(outcome.remeasureTokens)
        assertTrue(manager.rebuildRequired(COMPACTION_PROBE_SESSION))
        assertEquals(0, memory.compactCount)
        assertEquals(1, memory.buildCount)
    }

    @Test
    fun triggeredWithoutAppliedDoesNotRecompact() = runBlocking<Unit> {
        val memory = CompactionProbeMemory(
            ContextResult(
                renderedPrompt = "probe-prompt",
                contextUsage = 0.72,
                compactionTriggered = true,
                compactionApplied = false,
            ),
        )
        val manager = DefaultContextManager(memory)
        val outcome = manager.build(compactionProbeRequest())
        assertTrue(outcome.accepted)
        assertFalse(outcome.rebuildSystemPrompt)
        assertTrue(outcome.remeasureTokens)
        assertFalse(manager.rebuildRequired(COMPACTION_PROBE_SESSION))
        assertEquals(0, memory.compactCount)
        assertEquals(1, memory.buildCount)
    }

    @Test
    fun notTriggeredLeavesFlagsOff() = runBlocking<Unit> {
        val memory = CompactionProbeMemory(
            ContextResult(
                renderedPrompt = "probe-prompt",
                contextUsage = 0.25,
                compactionTriggered = false,
                compactionApplied = false,
            ),
        )
        val manager = DefaultContextManager(memory)
        val outcome = manager.build(compactionProbeRequest())
        assertTrue(outcome.accepted)
        assertFalse(outcome.rebuildSystemPrompt)
        assertFalse(outcome.remeasureTokens)
        assertEquals(0, memory.compactCount)
        assertEquals(1, memory.buildCount)
    }
}
