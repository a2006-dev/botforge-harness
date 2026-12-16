package com.botforge.harness.plugins

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.Skill
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolSpec
import kotlinx.serialization.json.JsonObject

fun interface Subscription {
    fun cancel()
}

val Subscription.None: Subscription = Subscription { }

interface PluginContext {
    val pluginId: String
    fun registerTool(spec: ToolSpec, executor: ToolExecutor)
    fun registerSkill(skill: Skill)
    fun onEvent(handler: (AgentEvent) -> Unit): Subscription
    fun <T : Any> service(type: Class<T>): T?
    val config: JsonObject
}

interface Plugin {
    val id: String
    val manifest: PluginManifest
    fun onEnable(ctx: PluginContext)
    fun onDisable(ctx: PluginContext)
}
