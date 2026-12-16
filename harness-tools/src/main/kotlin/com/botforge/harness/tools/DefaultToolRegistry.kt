package com.botforge.harness.tools

import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolSpec
import java.util.concurrent.ConcurrentHashMap

class DefaultToolRegistry : ToolRegistry {

    private val entries = ConcurrentHashMap<String, ToolExecutor>()

    override fun register(spec: ToolSpec, executor: ToolExecutor) {
        entries[spec.name] = executor
    }

    override fun unregister(name: String) {
        entries.remove(name)
    }

    override fun get(name: String): ToolExecutor? = entries[name]

    override fun list(): List<ToolSpec> = entries.keys
        .sorted()
        .mapNotNull { name -> entries[name]?.spec }

    fun isEmpty(): Boolean = entries.isEmpty()

    fun size(): Int = entries.size

    fun listNames(): List<String> = entries.keys.sorted()
}
