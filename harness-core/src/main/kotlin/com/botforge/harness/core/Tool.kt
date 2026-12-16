package com.botforge.harness.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class ToolCall(
    val callId: String,
    val name: String,
    val arguments: JsonObject = JsonObject(emptyMap()),
) {
    fun argumentString(key: String): String? =
        (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun argumentInt(key: String): Int? =
        (arguments[key] as? JsonPrimitive)?.content?.toIntOrNull()

    fun argumentBoolean(key: String): Boolean? =
        (arguments[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
}

sealed interface ToolResult {
    val callId: String

    data class Success(override val callId: String, val content: String) : ToolResult
    data class Failure(override val callId: String, val error: String) : ToolResult
    data class Progress(override val callId: String, val note: String) : ToolResult
    data class Denied(override val callId: String, val reason: String) : ToolResult

    companion object
}

fun ToolResult.contentOrNull(): String? = when (this) {
    is ToolResult.Success -> content
    is ToolResult.Failure -> "error: $error"
    is ToolResult.Progress -> note
    is ToolResult.Denied -> "denied: $reason"
}

fun ToolResult.isTerminal(): Boolean = this !is ToolResult.Progress
