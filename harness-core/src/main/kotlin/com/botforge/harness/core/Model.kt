package com.botforge.harness.core

import kotlinx.coroutines.flow.Flow

data class ModelRequest(
    val modelId: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolSpec>,
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    val stream: Boolean = true,
)

sealed interface ModelStreamEvent {
    data class TextDelta(val text: String) : ModelStreamEvent
    data class ToolCallDelta(val callId: String, val name: String, val argsDelta: String) : ModelStreamEvent
    data class ToolCallComplete(val call: ToolCall) : ModelStreamEvent
    data class Usage(val inputTokens: Int, val outputTokens: Int) : ModelStreamEvent
    data object Done : ModelStreamEvent
}

interface ModelGateway {
    fun complete(request: ModelRequest): Flow<ModelStreamEvent>
}

interface ModelProvider {
    val id: String
    fun isCompatible(modelId: String): Boolean
    fun complete(request: ModelRequest): Flow<ModelStreamEvent>
}
