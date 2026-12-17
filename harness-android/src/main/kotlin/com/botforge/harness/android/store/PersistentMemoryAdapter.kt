package com.botforge.harness.android.store

import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall

private const val USER_ROLE: String = "user"
private const val ASSISTANT_ROLE: String = "assistant"
private const val TOOL_ROLE: String = "tool"

fun renderMemoryMessageLines(message: StoredMemoryMessage): List<String> {
    val lines = ArrayList<String>()
    when (message.role) {
        USER_ROLE -> lines.add("user: ${message.text}")
        ASSISTANT_ROLE -> {
            lines.add("assistant: ${message.text}")
            for (call in message.toolCalls) {
                val arguments = HarnessJson.encode(call.arguments)
                lines.add("assistant_tool_call: ${call.callId} ${call.name} $arguments")
            }
        }
        TOOL_ROLE -> {
            val callId = message.toolCallId ?: message.messageId
            lines.add("tool_result: $callId ${message.text}")
        }
        else -> lines.add("${message.role}: ${message.text}")
    }
    return lines
}

class PersistentMemoryAdapter(
    private val store: MemoryMessageStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : MemoryAdapter {

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String) {
        store.append(StoredMemoryMessage(session, messageId, USER_ROLE, text, null, clock()))
    }

    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String) {
        store.append(StoredMemoryMessage(session, messageId, ASSISTANT_ROLE, text, null, clock()))
    }

    override suspend fun appendAssistantToolCalls(
        session: SessionKey,
        text: String,
        toolCalls: List<ToolCall>,
        messageId: String,
    ) {
        store.append(
            StoredMemoryMessage(
                session = session,
                messageId = messageId,
                role = ASSISTANT_ROLE,
                text = text,
                toolCallId = null,
                createdAt = clock(),
                toolCalls = toolCalls,
            ),
        )
    }

    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String) {
        store.append(StoredMemoryMessage(session, callId, TOOL_ROLE, result, callId, clock()))
    }

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        val parts = mutableListOf<String>()
        if (request.systemPrompt.isNotBlank()) parts.add(request.systemPrompt)
        for (message in store.read(session)) {
            parts.add(renderMemoryMessageLines(message).joinToString("\n"))
        }
        return ContextResult(renderedPrompt = parts.joinToString("\n\n"), contextUsage = 0.0)
    }

    override suspend fun extractMemories(session: SessionKey) {
    }

    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)

    override suspend fun close() {
        store.closeStore()
    }
}
