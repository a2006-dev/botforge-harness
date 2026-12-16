package com.botforge.harness.core

import kotlinx.serialization.Serializable

enum class MessageRole { SYSTEM, USER, ASSISTANT, TOOL }

@Serializable
data class ChatMessage(
    val role: MessageRole,
    val content: String,
    val toolCallId: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
    val name: String? = null,
) {
    companion object {
        fun system(content: String): ChatMessage = ChatMessage(MessageRole.SYSTEM, content)
        fun user(content: String): ChatMessage = ChatMessage(MessageRole.USER, content)
        fun assistant(content: String, toolCalls: List<ToolCall> = emptyList()): ChatMessage =
            ChatMessage(MessageRole.ASSISTANT, content, toolCalls = toolCalls)
        fun tool(callId: String, content: String): ChatMessage =
            ChatMessage(MessageRole.TOOL, content, toolCallId = callId)
    }
}

data class Usage(
    val inputTokens: Int,
    val outputTokens: Int,
)
