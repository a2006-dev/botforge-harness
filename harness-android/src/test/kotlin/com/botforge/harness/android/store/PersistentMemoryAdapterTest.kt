package com.botforge.harness.android.store

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PersistentMemoryAdapterTest {

    private class FakeStore : MemoryMessageStore {
        val rows = mutableListOf<StoredMemoryMessage>()
        var closed = false

        override suspend fun append(message: StoredMemoryMessage) {
            rows.add(message)
        }

        override suspend fun read(session: SessionKey): List<StoredMemoryMessage> =
            rows.filter { it.session == session }

        override suspend fun closeStore() {
            closed = true
        }
    }

    private val session = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-42")
    private val otherSession = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-7")

    @Test
    fun appendedMessagesAreStoredDurablyAndRenderedInOrder() = runBlocking<Unit> {
        val store = FakeStore()
        val adapter = PersistentMemoryAdapter(store, clock = { 1000L })
        adapter.appendUserMessage(session, "hi", "m-1")
        adapter.appendAssistantMessage(session, "hello", "m-2")
        adapter.appendToolMessage(session, "call-3", "tool-output")
        adapter.appendUserMessage(otherSession, "elsewhere", "m-9")
        assertEquals(
            listOf(
                StoredMemoryMessage(session, "m-1", "user", "hi", null, 1000L),
                StoredMemoryMessage(session, "m-2", "assistant", "hello", null, 1000L),
                StoredMemoryMessage(session, "call-3", "tool", "tool-output", "call-3", 1000L),
                StoredMemoryMessage(otherSession, "m-9", "user", "elsewhere", null, 1000L),
            ),
            store.rows,
        )
        val context = adapter.buildContext(session, ContextRequest(session, "next", "sys"))
        assertEquals("sys\n\nuser: hi\n\nassistant: hello\n\ntool: tool-output", context.renderedPrompt)
        assertEquals(0.0, context.contextUsage, 0.0)
    }

    @Test
    fun assistantToolCallsAreStoredAndRenderedAfterAssistantText() = runBlocking<Unit> {
        val store = FakeStore()
        val adapter = PersistentMemoryAdapter(store, clock = { 1000L })
        adapter.appendUserMessage(session, "hi", "m-1")
        adapter.appendAssistantToolCalls(
            session,
            "checking",
            listOf(
                ToolCall("call-1", "read_file"),
                ToolCall("call-2", "run_shell"),
            ),
            "m-2",
        )
        assertEquals(
            listOf(
                StoredMemoryMessage(session, "m-1", "user", "hi", null, 1000L),
                StoredMemoryMessage(
                    session = session,
                    messageId = "m-2",
                    role = "assistant",
                    text = "checking",
                    toolCallId = null,
                    createdAt = 1000L,
                    toolCalls = listOf(
                        ToolCall("call-1", "read_file"),
                        ToolCall("call-2", "run_shell"),
                    ),
                ),
            ),
            store.rows,
        )
        val context = adapter.buildContext(session, ContextRequest(session, "next", "sys"))
        assertEquals(
            "sys\n\nuser: hi\n\nassistant: checking [tool_calls: call-1:read_file, call-2:run_shell]",
            context.renderedPrompt,
        )
    }

    @Test
    fun buildContextDropsBlankSystemPromptAndReadsOnlyOwnSession() = runBlocking<Unit> {
        val store = FakeStore()
        val adapter = PersistentMemoryAdapter(store)
        adapter.appendUserMessage(otherSession, "elsewhere", "m-9")
        val empty = adapter.buildContext(session, ContextRequest(session, "next", "  "))
        assertEquals("", empty.renderedPrompt)
        adapter.appendUserMessage(session, "hi", "m-1")
        val withPrompt = adapter.buildContext(session, ContextRequest(session, "next", "sys"))
        assertEquals("sys\n\nuser: hi", withPrompt.renderedPrompt)
    }

    @Test
    fun extractCompactAndCloseFollowInMemorySemantics() = runBlocking<Unit> {
        val store = FakeStore()
        val adapter = PersistentMemoryAdapter(store)
        adapter.extractMemories(session)
        val compaction = adapter.compact(session)
        assertEquals(CompactionResult(session, false), compaction)
        assertFalse(compaction.compacted)
        adapter.close()
        assertTrue(store.closed)
    }
}
