package com.botforge.harness.memory

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class MemoryEngineToolCallsTest {

    private class RecordingPort : MemoryEnginePort {
        val messages = mutableListOf<MemoryMessage>()

        override suspend fun appendMessage(sessionScopeId: String, message: MemoryMessage): MessageRecord {
            messages.add(message)
            return MessageRecord(
                id = messages.size.toLong(),
                messageId = message.messageId,
                sessionScopeId = sessionScopeId,
                role = message.role,
                type = message.type,
                content = message.content,
                toolCallId = message.toolCallId,
            )
        }

        override suspend fun buildContext(sessionScopeId: String, request: ContextRequest): MemoryContextResult =
            MemoryContextResult("", 0.0)

        override suspend fun extractMemories(sessionScopeId: String, modelId: String): List<MemoryRecord> =
            emptyList()

        override suspend fun compactContext(sessionScopeId: String): MemoryCompactionResult =
            MemoryCompactionResult(sessionScopeId, false)

        override suspend fun close() {
        }
    }

    private val session = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-42")

    @Test
    fun assistantToolCallsRoundTripThroughMemoryMessage() = runBlocking<Unit> {
        val port = RecordingPort()
        val adapter = MemoryEngineAdapter(port)
        val calls = listOf(
            ToolCall("call-1", "read_file", JsonObject(mapOf("path" to JsonPrimitive("/a.txt")))),
            ToolCall(
                "call-2",
                "run_shell",
                JsonObject(mapOf("cmd" to JsonPrimitive("ls -la"), "timeout" to JsonPrimitive(30))),
            ),
        )
        adapter.appendAssistantToolCalls(session, "let me check", calls, "m-7")
        assertEquals(1, port.messages.size)
        val stored = port.messages[0]
        assertEquals("m-7", stored.messageId)
        assertEquals(MemoryRole.ASSISTANT, stored.role)
        assertEquals(MemoryMessageType.TEXT, stored.type)
        assertEquals("let me check", stored.content)
        val raw = stored.toolCallsJson ?: ""
        val decoded = HarnessJson.default.decodeFromString<List<ToolCall>>(raw)
        assertEquals(calls, decoded)
        assertEquals(listOf("call-1", "call-2"), decoded.map { it.callId })
        assertEquals(listOf("read_file", "run_shell"), decoded.map { it.name })
        assertEquals(JsonObject(mapOf("path" to JsonPrimitive("/a.txt"))), decoded[0].arguments)
        assertEquals(
            JsonObject(mapOf("cmd" to JsonPrimitive("ls -la"), "timeout" to JsonPrimitive(30))),
            decoded[1].arguments,
        )
    }
}
