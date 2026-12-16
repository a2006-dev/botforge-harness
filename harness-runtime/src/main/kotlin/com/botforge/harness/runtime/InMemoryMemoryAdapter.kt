package com.botforge.harness.runtime

import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.SessionKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class InMemoryMemoryAdapter : MemoryAdapter {

    private val sessions = ConcurrentHashMap<SessionKey, CopyOnWriteArrayList<String>>()

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit {
        record(session, USER_ROLE, text)
    }

    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit {
        record(session, ASSISTANT_ROLE, text)
    }

    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit {
        record(session, TOOL_ROLE, result)
    }

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        val parts = mutableListOf<String>()
        if (request.systemPrompt.isNotBlank()) parts.add(request.systemPrompt)
        parts.addAll(messages(session))
        return ContextResult(renderedPrompt = parts.joinToString("\n\n"), contextUsage = 0.0)
    }

    override suspend fun extractMemories(session: SessionKey): Unit = Unit

    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)

    override suspend fun close(): Unit = Unit

    private fun messages(session: SessionKey): List<String> = sessions[session]?.toList().orEmpty()

    private fun record(session: SessionKey, role: String, text: String) {
        sessions.computeIfAbsent(session) { CopyOnWriteArrayList<String>() }.add("$role: $text")
    }

    private companion object {
        const val USER_ROLE: String = "user"
        const val ASSISTANT_ROLE: String = "assistant"
        const val TOOL_ROLE: String = "tool"
    }
}
