package com.botforge.harness.memory

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextStatus
import com.botforge.harness.core.SessionKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemoryEngineAdapterTest {

    private class FakeEngine(
        private val contextResult: MemoryContextResult = MemoryContextResult("", 0.0),
        private val extracted: List<MemoryRecord> = emptyList(),
        private val compaction: MemoryCompactionResult? = null,
    ) : MemoryEnginePort {
        val appended = mutableListOf<Pair<String, MemoryMessage>>()
        val extractCalls = mutableListOf<Pair<String, String>>()
        val contextScopes = mutableListOf<String>()
        val compactScopes = mutableListOf<String>()
        var closed = false

        override suspend fun appendMessage(sessionScopeId: String, message: MemoryMessage): MessageRecord =
            MessageRecord(
                id = appended.size.toLong(),
                messageId = message.messageId,
                sessionScopeId = sessionScopeId,
                role = message.role,
                type = message.type,
                content = message.content,
                toolCallId = message.toolCallId,
            ).also { appended += sessionScopeId to message }

        override suspend fun buildContext(sessionScopeId: String, request: ContextRequest): MemoryContextResult {
            contextScopes += sessionScopeId
            return contextResult
        }

        override suspend fun extractMemories(sessionScopeId: String, modelId: String): List<MemoryRecord> {
            extractCalls += sessionScopeId to modelId
            return extracted
        }

        override suspend fun compactContext(sessionScopeId: String): MemoryCompactionResult {
            compactScopes += sessionScopeId
            return compaction ?: MemoryCompactionResult(sessionScopeId, false)
        }

        override suspend fun close() {
            closed = true
        }
    }

    private val session = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-42")
    private val scopeId = "qq|bot-1|GROUP|chat-42"

    @Test
    fun appendMessagesMapRolesTypesAndScope() = runBlocking {
        val engine = FakeEngine()
        val adapter = MemoryEngineAdapter(engine)
        adapter.appendUserMessage(session, "hello", "m-1")
        adapter.appendAssistantMessage(session, "hi there", "m-2")
        adapter.appendToolMessage(session, "call-9", "tool output")
        assertEquals(3, engine.appended.size)
        assertEquals(listOf(scopeId, scopeId, scopeId), engine.appended.map { it.first })
        assertEquals(
            listOf(
                MemoryMessage("m-1", MemoryRole.USER, MemoryMessageType.TEXT, "hello"),
                MemoryMessage("m-2", MemoryRole.ASSISTANT, MemoryMessageType.TEXT, "hi there"),
                MemoryMessage("call-9", MemoryRole.TOOL, MemoryMessageType.TOOL_RESULT, "tool output", "call-9"),
            ),
            engine.appended.map { it.second },
        )
    }

    @Test
    fun buildContextTranslatesBlocksAndStatuses() = runBlocking {
        val engine = FakeEngine(
            contextResult = MemoryContextResult(
                renderedPrompt = "prompt",
                contextUsage = 0.25,
                compactionTriggered = true,
                compactionApplied = true,
                blocks = listOf(MemoryContextBlock("recent", "body", 12)),
                status = MemoryContextStatus.BUDGET_INSUFFICIENT,
                inputTokens = 34,
            ),
        )
        val request = ContextRequest(session, "current", "system")
        val result = MemoryEngineAdapter(engine).buildContext(session, request)
        assertEquals(listOf(scopeId), engine.contextScopes)
        assertEquals("prompt", result.renderedPrompt)
        assertEquals(0.25, result.contextUsage, 0.0)
        assertTrue(result.compactionTriggered)
        assertTrue(result.compactionApplied)
        assertEquals(listOf("recent"), result.blocks.map { it.kind })
        assertEquals(listOf("body"), result.blocks.map { it.text })
        assertEquals(listOf(12), result.blocks.map { it.tokens })
        assertEquals(ContextStatus.BUDGET_INSUFFICIENT, result.status)
        assertEquals(34, result.inputTokens)
    }

    @Test
    fun extractMemoriesUsesConfiguredModelId() = runBlocking {
        val engine = FakeEngine(extracted = listOf(MemoryRecord("r-1", scopeId, "d", "text")))
        MemoryEngineAdapter(engine, defaultModelId = "model-x").extractMemories(session)
        MemoryEngineAdapter(engine).extractMemories(session)
        assertEquals(listOf(scopeId to "model-x", scopeId to "default"), engine.extractCalls)
    }

    @Test
    fun compactMapsResultAndCloseDelegates() = runBlocking {
        val engine = FakeEngine(
            compaction = MemoryCompactionResult(
                sessionScopeId = scopeId,
                compacted = true,
                summary = "short",
                usageBefore = 0.9,
                usageAfter = 0.3,
            ),
        )
        val adapter = MemoryEngineAdapter(engine)
        val result = adapter.compact(session)
        assertEquals(listOf(scopeId), engine.compactScopes)
        assertEquals(
            CompactionResult(session, true, "short", 0.9, 0.3),
            result,
        )
        adapter.close()
        assertTrue(engine.closed)
    }
}
