package com.botforge.harness.model

import com.botforge.harness.core.ChatMessage
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.MessageRole
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal object OpenAiWireFormat {

    fun encodeRequest(request: ModelRequest, stream: Boolean): String = buildJsonObject {
        put("model", request.modelId)
        put("stream", stream)
        if (stream) {
            putJsonObject("stream_options") { put("include_usage", true) }
        }
        request.temperature?.let { put("temperature", it) }
        request.maxOutputTokens?.let { put("max_tokens", it) }
        put("messages", buildJsonArray {
            request.messages.forEach { add(encodeMessage(it)) }
        })
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                request.tools.forEach { add(encodeTool(it)) }
            })
        }
    }.toString()

    private fun encodeMessage(message: ChatMessage): JsonObject = buildJsonObject {
        put("role", roleName(message.role))
        when (message.role) {
            MessageRole.TOOL -> {
                put("content", message.content)
                message.toolCallId?.let { put("tool_call_id", it) }
            }
            MessageRole.ASSISTANT -> {
                put("content", message.content)
                if (message.toolCalls.isNotEmpty()) {
                    put("tool_calls", buildJsonArray {
                        message.toolCalls.forEach { call ->
                            add(buildJsonObject {
                                put("id", call.callId)
                                put("type", "function")
                                putJsonObject("function") {
                                    put("name", call.name)
                                    put("arguments", HarnessJson.encode(call.arguments))
                                }
                            })
                        }
                    })
                }
            }
            else -> {
                put("content", message.content)
                message.name?.let { put("name", it) }
            }
        }
    }

    private fun roleName(role: MessageRole): String = when (role) {
        MessageRole.SYSTEM -> "system"
        MessageRole.USER -> "user"
        MessageRole.ASSISTANT -> "assistant"
        MessageRole.TOOL -> "tool"
    }

    private fun encodeTool(spec: ToolSpec): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", spec.name)
            put("description", spec.description)
            put("parameters", spec.parameters.toJson())
        }
    }
}

internal object ClaudeWireFormat {

    fun encodeRequest(request: ModelRequest, stream: Boolean): String = buildJsonObject {
        put("model", request.modelId)
        put("max_tokens", request.maxOutputTokens ?: DEFAULT_MAX_TOKENS)
        put("stream", stream)
        request.temperature?.let { put("temperature", it) }
        val systemParts = request.messages.filter { it.role == MessageRole.SYSTEM }.map { it.content }
        if (systemParts.isNotEmpty()) {
            put("system", systemParts.joinToString("\n\n"))
        }
        putJsonArray("messages") {
            request.messages.filter { it.role != MessageRole.SYSTEM }.forEach { add(encodeMessage(it)) }
        }
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                request.tools.forEach { add(encodeTool(it)) }
            })
        }
    }.toString()

    private fun encodeMessage(message: ChatMessage): JsonObject = buildJsonObject {
        put("role", if (message.role == MessageRole.ASSISTANT) "assistant" else "user")
        put("content", encodeContent(message))
    }

    private fun encodeContent(message: ChatMessage): JsonArray = buildJsonArray {
        when (message.role) {
            MessageRole.ASSISTANT -> {
                if (message.content.isNotEmpty()) {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", message.content)
                    })
                }
                message.toolCalls.forEach { call ->
                    add(buildJsonObject {
                        put("type", "tool_use")
                        put("id", call.callId)
                        put("name", call.name)
                        put("input", call.arguments)
                    })
                }
            }
            MessageRole.TOOL -> {
                val toolMessage = message
                add(buildJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", toolMessage.toolCallId ?: "")
                    put("content", toolMessage.content)
                })
            }
            else -> {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", message.content)
                })
            }
        }
    }

    private fun encodeTool(spec: ToolSpec): JsonObject = buildJsonObject {
        put("name", spec.name)
        put("description", spec.description)
        put("input_schema", spec.parameters.toJson())
    }

    const val DEFAULT_MAX_TOKENS: Int = 4096
}
