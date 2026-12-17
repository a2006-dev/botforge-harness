package com.botforge.harness.core

interface ContextManager {
    suspend fun buildContext(request: ContextRequest): ContextResult
}

interface MemoryAdapter {
    suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String)
    suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String)
    suspend fun appendAssistantToolCalls(
        session: SessionKey,
        text: String,
        toolCalls: List<ToolCall>,
        messageId: String,
    ) {
        appendAssistantMessage(session, text, messageId)
    }
    suspend fun appendToolMessage(session: SessionKey, callId: String, result: String)
    suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult
    suspend fun extractMemories(session: SessionKey)
    suspend fun compact(session: SessionKey): CompactionResult
    suspend fun close()
}
