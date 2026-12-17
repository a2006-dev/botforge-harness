package com.botforge.harness.memory

import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import kotlinx.serialization.encodeToString

class MemoryEngineAdapter(
    private val engine: MemoryEnginePort,
    private val defaultModelId: String = "default",
) : MemoryAdapter {

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String) {
        engine.appendMessage(
            SessionScopeIds.of(session),
            MemoryMessage(
                messageId = messageId,
                role = MemoryRole.USER,
                type = MemoryMessageType.TEXT,
                content = text,
            ),
        )
    }

    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String) {
        engine.appendMessage(
            SessionScopeIds.of(session),
            MemoryMessage(
                messageId = messageId,
                role = MemoryRole.ASSISTANT,
                type = MemoryMessageType.TEXT,
                content = text,
            ),
        )
    }

    override suspend fun appendAssistantToolCalls(
        session: SessionKey,
        text: String,
        toolCalls: List<ToolCall>,
        messageId: String,
    ) {
        engine.appendMessage(
            SessionScopeIds.of(session),
            MemoryMessage(
                messageId = messageId,
                role = MemoryRole.ASSISTANT,
                type = MemoryMessageType.TEXT,
                content = text,
                toolCallsJson = HarnessJson.default.encodeToString(toolCalls),
            ),
        )
    }

    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String) {
        engine.appendMessage(
            SessionScopeIds.of(session),
            MemoryMessage(
                messageId = callId,
                role = MemoryRole.TOOL,
                type = MemoryMessageType.TOOL_RESULT,
                content = result,
                toolCallId = callId,
            ),
        )
    }

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        engine.buildContext(SessionScopeIds.of(session), request).toContextResult()

    override suspend fun extractMemories(session: SessionKey) {
        engine.extractMemories(SessionScopeIds.of(session), defaultModelId)
    }

    override suspend fun compact(session: SessionKey): CompactionResult =
        engine.compactContext(SessionScopeIds.of(session)).toCompactionResult(session)

    override suspend fun close() {
        engine.close()
    }
}
