package com.botforge.harness.plugins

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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class DeclarativeToolSpec(
    val name: String,
    val description: String = "",
    val parameters: JsonObject = JsonObject(emptyMap()),
    val template: String = "",
    val effect: String = "",
)

@Serializable
data class DeclarativeSkillSpec(
    val id: String,
    val name: String = "",
    val description: String = "",
    val prompt: String = "",
    val triggers: List<String> = emptyList(),
)

class DeclarativePlugin(
    override val manifest: PluginManifest,
    val directory: Path? = null,
) : Plugin {

    override val id: String = manifest.id

    override fun onEnable(ctx: PluginContext) {
        manifest.declarativeTools.forEach { declaration ->
            if (declaration.name.isBlank()) return@forEach
            val spec = toolSpec(declaration)
            ctx.registerTool(spec, DeclarativeToolExecutor(spec, declaration))
        }
        manifest.declarativeSkills.forEach { skill ->
            if (skill.id.isBlank()) return@forEach
            ctx.registerSkill(
                Skill(
                    id = skill.id,
                    name = skill.name,
                    description = skill.description,
                    prompt = skill.prompt,
                    triggers = skill.triggers.toSet(),
                ),
            )
        }
    }

    override fun onDisable(ctx: PluginContext) = Unit

    private class DeclarativeToolExecutor(
        override val spec: ToolSpec,
        private val declaration: DeclarativeToolSpec,
    ) : ToolExecutor {

        override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> =
            flowOf(ToolResult.Success(call.callId, DeclarativePlugin.render(declaration.template, call)))
    }

    companion object {

        fun toolSpec(declaration: DeclarativeToolSpec): ToolSpec = ToolSpec(
            name = declaration.name,
            description = declaration.description,
            parameters = JsonSchema(declaration.parameters),
            effect = effectOf(declaration.effect),
            approval = ApprovalMode.INHERIT,
            concurrencySafe = true,
        )

        fun effectOf(effect: String): ToolEffect = when (effect.trim().uppercase()) {
            "WRITE" -> ToolEffect.WRITE
            else -> ToolEffect.READ
        }

        fun render(template: String, call: ToolCall): String {
            if (template.isBlank()) return template
            var rendered = template
            call.arguments.forEach { (key, element) ->
                val value = (element as? JsonPrimitive)?.content ?: return@forEach
                rendered = rendered.replace("\${" + key + "}", value)
            }
            return rendered
        }
    }
}
