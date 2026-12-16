package com.botforge.harness.mcp

import kotlinx.serialization.json.JsonObject

interface McpConnection {
    val id: String
    suspend fun listTools(): List<McpTool>
    suspend fun callTool(name: String, args: JsonObject): McpCallResult
    suspend fun close()
}

interface McpManager {
    suspend fun connect(config: McpServerConfig): McpConnection
    suspend fun disconnect(serverId: String)
    fun connections(): List<McpConnection>
}
