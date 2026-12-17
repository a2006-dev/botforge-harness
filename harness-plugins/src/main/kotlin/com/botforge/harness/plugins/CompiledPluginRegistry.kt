package com.botforge.harness.plugins

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.Skill
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object CompiledPluginRegistry {

    const val ECHO_ID: String = "echo"

    fun default(): (PluginManifest, Path?) -> Plugin? = { manifest, directory -> create(manifest, directory) }

    fun create(manifest: PluginManifest, directory: Path?): Plugin? = when {
        manifest.id == ECHO_ID -> EchoPlugin(manifest, directory)
        manifest.declarativeTools.isNotEmpty() -> DeclarativePlugin(manifest, directory)
        else -> null
    }
}

class EchoPlugin(
    override val manifest: PluginManifest,
    val directory: Path? = null,
) : Plugin {

    override val id: String = manifest.id

    private val observedEvents = AtomicInteger(0)

    override fun onEnable(ctx: PluginContext) {
        val pingSpec = echoSpec()
        ctx.registerTool(
            pingSpec,
            object : ToolExecutor {
                override val spec: ToolSpec = pingSpec

                override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> =
                    flowOf(ToolResult.Success(call.callId, call.argumentString("text") ?: ""))
            },
        )
        ctx.registerSkill(guideSkill())
        ctx.onEvent { event: AgentEvent -> observedEvents.incrementAndGet() }
    }

    override fun onDisable(ctx: PluginContext) = Unit

    fun observedEventCount(): Int = observedEvents.get()

    companion object {

        const val TOOL_NAME: String = "echo.ping"

        const val SKILL_ID: String = "echo-guide"

        fun echoSpec(): ToolSpec = ToolSpec(
            name = TOOL_NAME,
            description = "回显输入文本",
            parameters = JsonSchema.objectOf(
                properties = mapOf("text" to JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string"))))),
                required = listOf("text"),
            ),
            effect = ToolEffect.READ,
            approval = ApprovalMode.INHERIT,
            concurrencySafe = true,
        )

        fun guideSkill(): Skill = Skill(
            id = SKILL_ID,
            name = "Echo Guide",
            description = "说明 echo.ping 工具的用法",
            prompt = "需要回显文本时调用 echo.ping，参数 text 为待回显的字符串。",
            triggers = setOf("echo", "回显"),
        )
    }
}
