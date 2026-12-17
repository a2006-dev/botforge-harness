package com.botforge.harness.plugins

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.Skill
import com.botforge.harness.core.SkillRegistry
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolSpec
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.JsonObject

interface PluginRegistrationSink {
    fun registerTool(pluginId: String, spec: ToolSpec, executor: ToolExecutor): Boolean
    fun registerSkill(pluginId: String, skill: Skill): Boolean
    fun addEventHandler(pluginId: String, handler: (AgentEvent) -> Unit): Subscription
    fun removeEventHandler(subscription: Subscription)
    fun unregisterTool(name: String, executor: ToolExecutor)
    fun unregisterSkill(id: String)
}

class ManagedPluginContext(
    override val pluginId: String,
    override val config: JsonObject,
    private val sink: PluginRegistrationSink,
    private val serviceProvider: (Class<*>) -> Any?,
) : PluginContext {

    private val tools = mutableListOf<ManagedTool>()
    private val skills = mutableListOf<String>()
    private val subscriptions = CopyOnWriteArrayList<Subscription>()
    private var disposed: Boolean = false

    override fun registerTool(spec: ToolSpec, executor: ToolExecutor) {
        check(!disposed) { "plugin $pluginId context is already disposed" }
        if (sink.registerTool(pluginId, spec, executor)) {
            tools += ManagedTool(spec.name, executor)
        }
    }

    override fun registerSkill(skill: Skill) {
        check(!disposed) { "plugin $pluginId context is already disposed" }
        if (sink.registerSkill(pluginId, skill)) {
            skills += skill.id
        }
    }

    override fun onEvent(handler: (AgentEvent) -> Unit): Subscription {
        check(!disposed) { "plugin $pluginId context is already disposed" }
        val subscription = sink.addEventHandler(pluginId, handler)
        subscriptions += subscription
        return Subscription {
            if (subscriptions.remove(subscription)) {
                sink.removeEventHandler(subscription)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> service(type: Class<T>): T? = serviceProvider(type) as T?

    fun registeredToolNames(): List<String> = tools.map { it.name }

    fun registeredSkillIds(): List<String> = skills.toList()

    fun dispose() {
        if (disposed) return
        disposed = true
        subscriptions.forEach { subscription ->
            runCatching { sink.removeEventHandler(subscription) }
        }
        subscriptions.clear()
        skills.asReversed().forEach { id ->
            runCatching { sink.unregisterSkill(id) }
        }
        skills.clear()
        tools.asReversed().forEach { tool ->
            runCatching { sink.unregisterTool(tool.name, tool.executor) }
        }
        tools.clear()
    }

    private data class ManagedTool(val name: String, val executor: ToolExecutor)
}

interface PluginCatalog {
    fun hasTool(name: String): Boolean
    fun hasSkill(id: String): Boolean
    fun hasService(name: String): Boolean
}

class ToolRegistryCatalog(
    private val toolRegistry: ToolRegistry?,
    private val skillRegistry: SkillRegistry? = null,
    private val serviceNames: Set<String> = emptySet(),
) : PluginCatalog {
    override fun hasTool(name: String): Boolean = toolRegistry?.get(name) != null

    override fun hasSkill(id: String): Boolean = skillRegistry?.list()?.any { it.id == id } ?: false

    override fun hasService(name: String): Boolean =
        serviceNames.any { it.equals(name, ignoreCase = true) }
}

interface PluginLogger {
    fun record(message: String, error: Throwable? = null)
}

class RecordingPluginLogger : PluginLogger {
    private val entries = CopyOnWriteArrayList<String>()

    override fun record(message: String, error: Throwable?) {
        val detail = error?.let { ": ${it.message ?: it.javaClass.simpleName}" } ?: ""
        entries += message + detail
    }

    fun messages(): List<String> = entries.toList()
}

object NoopPluginLogger : PluginLogger {
    override fun record(message: String, error: Throwable?) = Unit
}
