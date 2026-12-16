package com.botforge.harness.plugins

interface PluginManager {
    suspend fun loadAll()
    suspend fun enable(pluginId: String): Boolean
    suspend fun disable(pluginId: String)
    suspend fun reload(pluginId: String)
    fun list(): List<PluginInfo>
}
