package com.botforge.harness.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DefaultMcpManager(
    private val connectionFactory: (McpServerConfig) -> StreamableHttpMcpConnection = { config ->
        StreamableHttpMcpConnection(config.id, config)
    },
) : McpManager {

    private val mutex = Mutex()
    private val active = LinkedHashMap<String, StreamableHttpMcpConnection>()

    override suspend fun connect(config: McpServerConfig): McpConnection = mutex.withLock {
        active[config.id]?.let { existing ->
            if (!existing.isClosed()) return@withLock existing
            active.remove(config.id)
        }
        val connection = connectionFactory(config)
        try {
            connection.initialize()
        } catch (e: Exception) {
            runCatching { connection.close() }
            throw e
        }
        active[config.id] = connection
        connection
    }

    override suspend fun disconnect(serverId: String) {
        val connection = mutex.withLock { active.remove(serverId) }
        connection?.close()
    }

    override fun connections(): List<McpConnection> = synchronized(active) { active.values.toList() }
}
