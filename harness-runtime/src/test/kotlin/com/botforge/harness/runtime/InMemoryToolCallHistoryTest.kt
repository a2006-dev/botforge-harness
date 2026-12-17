package com.botforge.harness.runtime

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertTrue

private val TOOLCALL_SESSION = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-toolcalls")

class InMemoryToolCallHistoryTest {

    @Test
    fun assistantToolCallsAreRenderedInOrderAfterTheAssistantText() = runBlocking<Unit> {
        val adapter = InMemoryMemoryAdapter()
        val arguments = JsonObject(mapOf("path" to JsonPrimitive("notes.txt")))
        adapter.appendUserMessage(TOOLCALL_SESSION, "read it", "m1")
        adapter.appendAssistantToolCalls(
            TOOLCALL_SESSION,
            "let me check",
            listOf(ToolCall("call-1", "read_file", arguments)),
            "m2",
        )
        adapter.appendToolMessage(TOOLCALL_SESSION, "call-1", "file body")
        val context = adapter.buildContext(
            TOOLCALL_SESSION,
            ContextRequest(TOOLCALL_SESSION, "next", "sys", modelContextWindow = 10_000),
        )
        val prompt = context.renderedPrompt
        assertTrue(prompt.contains("user: read it"))
        assertTrue(prompt.contains("assistant: let me check"))
        assertTrue(prompt.contains("assistant_tool_call: call-1 read_file"))
        assertTrue(prompt.contains("notes.txt"))
        assertTrue(prompt.contains("tool: file body"))
        assertTrue(prompt.indexOf("assistant: let me check") < prompt.indexOf("assistant_tool_call: call-1"))
        assertTrue(prompt.indexOf("assistant_tool_call: call-1") < prompt.indexOf("tool: file body"))
        assertTrue(context.inputTokens > 0)
    }
}
