package com.botforge.harness.mcp

import kotlinx.serialization.json.JsonObject

data class McpServerConfig(
    val id: String,
    val endpoint: String,
    val bearerToken: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val toolsAllow: Set<String>? = null,
)

data class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val readOnlyHint: Boolean = false,
)

data class McpCallResult(
    val content: String,
    val isError: Boolean,
)

class McpException(
    message: String,
    val code: Int? = null,
    val status: Int? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class McpTimeoutException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class McpDisconnectedException(
    message: String,
) : RuntimeException(message)
