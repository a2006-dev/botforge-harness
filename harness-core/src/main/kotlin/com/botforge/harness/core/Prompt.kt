package com.botforge.harness.core

data class PromptSection(
    val name: String,
    val order: Int,
    val text: (PromptContext) -> String,
    val interpolate: Boolean = true,
    val complete: Boolean = false,
    val replacement: String? = null,
    val retirement: String? = null,
)

data class PromptContext(
    val session: SessionKey,
    val caller: UserIdentity,
    val tools: List<ToolSpec> = emptyList(),
    val skills: List<Skill> = emptyList(),
    val chatType: ChatType = session.chatType,
    val groupName: String? = null,
    val sessionLabel: String? = null,
    val nowMillis: Long? = null,
)

sealed interface SystemWrite {
    val text: String
    val sectionName: String?
    data class Append(override val text: String, override val sectionName: String? = null, val notice: String? = null) : SystemWrite
    data class Replace(override val text: String, override val sectionName: String? = null) : SystemWrite
    data class Retire(override val text: String, override val sectionName: String) : SystemWrite
}

data class CommittedProjection(
    val sections: Map<String, CommittedSection>,
    val rebuildRequired: Boolean,
)

data class CommittedSection(val order: Int, val text: String)

interface SystemPromptBuilder {
    fun add(section: PromptSection)
    fun add(scope: String, section: PromptSection)
    fun build(ctx: PromptContext, scope: String? = null): String
    fun snapshotText(ctx: PromptContext, scope: String? = null): String
    fun updates(ctx: PromptContext, rebuild: Boolean = false, scope: String? = null): List<SystemWrite>
    fun commit(writes: List<SystemWrite>)
    fun markRebuildRequired()
    fun markRebuildRequired(scope: String)
    fun projection(): CommittedProjection
    fun projection(scope: String): CommittedProjection
    fun restore(projection: CommittedProjection)
    fun restore(scope: String, projection: CommittedProjection)
}

class DefaultSystemPromptBuilder(
    initialSections: List<PromptSection>? = null,
    private val personaPrefix: String = "",
    private val personaSuffix: String = "",
    private val includeHarnessIdentity: Boolean = true,
    private val includeRuntimeContext: Boolean = true,
    private val toolOrder: List<String>? = null,
) : SystemPromptBuilder {

    private val scopes = LinkedHashMap<String, LinkedHashMap<String, PromptSection>>()

    private val committedByScope = LinkedHashMap<String, LinkedHashMap<String, CommittedSection>>()

    private val rebuildByScope = LinkedHashMap<String, Boolean>()

    private var lastCaptured: List<CapturedSection> = emptyList()

    private var lastScope: String = GLOBAL_SCOPE

    private data class CapturedSection(val name: String, val order: Int, val text: String)

    private fun committedFor(scope: String): LinkedHashMap<String, CommittedSection> =
        committedByScope.getOrPut(scope) { LinkedHashMap() }

    private fun rebuildFor(scope: String): Boolean = rebuildByScope[scope] == true

    init {
        (initialSections ?: defaultSections(personaPrefix, personaSuffix, includeHarnessIdentity, toolOrder)).forEach { add(it) }
    }

    override fun add(section: PromptSection) {
        scopeScope(GLOBAL_SCOPE)[section.name] = section
    }

    override fun add(scope: String, section: PromptSection) {
        scopeScope(scope)[section.name] = section
    }

    private fun resolveSections(scope: String?): Map<String, PromptSection> {
        if (scope == null || scope == GLOBAL_SCOPE) return scopeScope(GLOBAL_SCOPE)
        val merged = LinkedHashMap<String, PromptSection>()
        merged.putAll(scopeScope(GLOBAL_SCOPE))
        merged.putAll(scopeScope(scope))
        return merged
    }

    private fun scopeScope(scope: String): LinkedHashMap<String, PromptSection> =
        scopes.getOrPut(scope) { LinkedHashMap() }

    override fun updates(ctx: PromptContext, rebuild: Boolean, scope: String?): List<SystemWrite> {
        val effectiveScope = scope ?: GLOBAL_SCOPE
        val captured = capturedSections(ctx, effectiveScope)
        lastCaptured = captured
        lastScope = effectiveScope
        val committed = committedFor(effectiveScope)
        if (rebuild || rebuildFor(effectiveScope)) {
            rebuildByScope[effectiveScope] = false
            return listOf(SystemWrite.Replace(captured.joinToString("\n\n") { it.text }))
        }
        if (committed.isEmpty()) {
            val initial = captured.joinToString("\n\n") { it.text }
            return if (initial.isBlank()) emptyList() else listOf(SystemWrite.Append(initial))
        }
        val merged = resolveSections(effectiveScope)
        val writes = mutableListOf<SystemWrite>()
        captured.forEach { section ->
            val previous = committed[section.name]
            if (previous == null) {
                if (section.text.isNotBlank()) writes += SystemWrite.Append(section.text, section.name)
            } else if (previous.text != section.text || previous.order != section.order) {
                val notice = merged[section.name]?.replacement ?: "The instructions from ${section.name} have been updated."
                writes += if (section.text.isBlank()) SystemWrite.Retire(merged[section.name]?.retirement ?: "The earlier instructions from ${section.name} no longer apply.", section.name)
                else SystemWrite.Append(section.text, section.name, notice)
            }
        }
        val capturedNames = captured.map { it.name }.toSet()
        committed.keys.filter { it !in capturedNames }.forEach { name ->
            writes += SystemWrite.Retire(merged[name]?.retirement ?: "The earlier instructions from $name no longer apply.", name)
        }
        return writes
    }

    override fun commit(writes: List<SystemWrite>) {
        val committed = committedFor(lastScope)
        writes.forEach { write ->
            when (write) {
                is SystemWrite.Replace -> {
                    committed.clear()
                    lastCaptured.filter { it.text.isNotBlank() }.forEach { committed[it.name] = CommittedSection(it.order, it.text) }
                    rebuildByScope[lastScope] = false
                }
                is SystemWrite.Retire -> committed.remove(write.sectionName)
                is SystemWrite.Append -> write.sectionName?.let { name ->
                    val order = lastCaptured.firstOrNull { it.name == name }?.order ?: 0
                    committed[name] = CommittedSection(order, write.text)
                }
            }
        }
    }

    override fun markRebuildRequired() {
        rebuildByScope[GLOBAL_SCOPE] = true
    }

    override fun markRebuildRequired(scope: String) {
        rebuildByScope[scope] = true
    }

    override fun projection(): CommittedProjection = projection(GLOBAL_SCOPE)

    override fun projection(scope: String): CommittedProjection {
        val committed = committedFor(scope)
        return CommittedProjection(committed.toMap(), rebuildByScope[scope] == true)
    }

    override fun restore(projection: CommittedProjection) {
        restore(GLOBAL_SCOPE, projection)
    }

    override fun restore(scope: String, projection: CommittedProjection) {
        val committed = committedFor(scope)
        committed.clear()
        committed.putAll(projection.sections)
        rebuildByScope[scope] = projection.rebuildRequired
    }

    private fun capturedSections(ctx: PromptContext, scope: String?): List<CapturedSection> {
        val merged = resolveSections(scope)
        val rendered = merged.values
            .filter { it.order != SESSION_SECTION_ORDER }
            .sortedWith(compareBy({ it.order }, { it.name }))
            .map { CapturedSection(it.name, it.order, render(it, ctx).trim()) }
        val complete = rendered.filter { merged[it.name]?.complete == true }
        if (complete.isNotEmpty()) return complete
        return rendered
    }

    override fun build(ctx: PromptContext, scope: String?): String =
        capturedSections(ctx, scope)
            .filter { it.text.isNotBlank() }
            .joinToString("\n\n") { it.text }

    override fun snapshotText(ctx: PromptContext, scope: String?): String {
        if (!includeRuntimeContext) return ""
        val section = resolveSections(scope ?: GLOBAL_SCOPE).values.firstOrNull { it.order == SESSION_SECTION_ORDER }
        val rendered = section?.let { render(it, ctx) }?.takeIf { it.isNotBlank() }
        return rendered ?: defaultSnapshot(ctx)
    }

    private fun render(section: PromptSection, ctx: PromptContext): String {
        val raw = section.text(ctx)
        if (!section.interpolate) return raw
        return interpolate(raw, ctx)
    }

    companion object {
        const val GLOBAL_SCOPE: String = "global"

        const val SESSION_SECTION_ORDER: Int = 20

        fun defaultSections(
            personaPrefix: String = "",
            personaSuffix: String = "",
            includeHarnessIdentity: Boolean = true,
            toolOrder: List<String>? = null,
        ): List<PromptSection> = listOf(
            PromptSection(NAME_IDENTITY, -1000, { if (includeHarnessIdentity) identityText() else "" }),
            PromptSection(NAME_PERSONA_PREFIX, 0, { personaPrefix.trim() }),
            PromptSection(NAME_TOOLS, 100, { toolsText(it, orderedTools(it, toolOrder)) }),
            PromptSection(NAME_SKILLS, 300, { skillsText(it) }),
            PromptSection(NAME_EXTRA, 400, { "" }),
            PromptSection(NAME_SESSION, SESSION_SECTION_ORDER, { sessionSnapshot(it) }),
            PromptSection(NAME_PERSONA_SUFFIX, 10200, { personaSuffix.trim() }),
        )

        fun orderedTools(ctx: PromptContext, toolOrder: List<String>? = null): List<ToolSpec> {
            val order = toolOrder ?: return ctx.tools
            val rest = order.indexOf("<unlisted-tools>")
            val listed = order.filter { it != "<unlisted-tools>" }
            val ordered = listed.mapNotNull { name -> ctx.tools.firstOrNull { it.name == name } }.toMutableList()
            if (rest >= 0) {
                val known = listed.toSet()
                val unlisted = ctx.tools.filter { it.name !in known }
                ordered.addAll(unlisted)
            }
            return ordered
        }

        const val NAME_IDENTITY: String = "identity"
        const val NAME_PERSONA_PREFIX: String = "persona:prefix"
        const val NAME_PERSONA_SUFFIX: String = "persona:suffix"
        const val NAME_SESSION: String = "session"
        const val NAME_TOOLS: String = "tools"
        const val NAME_RULES: String = "rules"
        const val NAME_SKILLS: String = "skills"
        const val NAME_EXTRA: String = "extra"

        fun interpolate(text: String, ctx: PromptContext): String {
            if (!text.contains("{{")) return text
            val values = variables(ctx)
            val unresolved = mutableListOf<String>()
            val result = Regex("\\{\\{\\s*([A-Za-z0-9_.]+)\\s*\\}\\}").replace(text) { match ->
                values[match.groupValues[1]] ?: run {
                    unresolved += match.groupValues[1]
                    match.value
                }
            }
            if (unresolved.isNotEmpty()) throw IllegalArgumentException("Unresolved prompt variable: ${unresolved.joinToString(",")}")
            return result
        }

        fun variables(ctx: PromptContext): Map<String, String> = buildMap {
            put("session.platform", ctx.session.platform)
            put("session.botAccountId", ctx.session.botAccountId)
            put("session.chatType", ctx.session.chatType.name)
            put("session.chatId", ctx.session.chatId)
            put("caller.userId", ctx.caller.userId)
            put("caller.displayName", ctx.caller.displayName ?: ctx.caller.userId)
            put("caller.isOwner", ctx.caller.isOwner.toString())
            put("caller.roles", ctx.caller.roles.joinToString(",") { it.name })
            put("chatType", ctx.chatType.name)
            put("groupName", ctx.groupName ?: "")
            put("sessionLabel", ctx.sessionLabel ?: ctx.session.chatId)
            put("tools.count", ctx.tools.size.toString())
            put("skills.count", ctx.skills.size.toString())
            put("now", ctx.nowMillis?.toString() ?: "")
        }

        fun identityText(): String = "You are an AI agent powered by BotForge Harness, running on a phone."

        fun sessionSnapshot(ctx: PromptContext): String = buildString {
            append("[system-reminder]\n")
            append("Platform: ").append(ctx.session.platform).append('\n')
            append("Chat type: ").append(ctx.chatType.name).append('\n')
            append("Chat id: ").append(ctx.session.chatId).append('\n')
            append("Speaker: ").append(ctx.caller.displayName ?: ctx.caller.userId)
            if (ctx.caller.isOwner) append(" (owner)")
            append('\n')
            append("Platform role: ").append(
                if (ctx.caller.roles.isEmpty()) "MEMBER" else ctx.caller.roles.joinToString("/") { it.name }
            )
            ctx.groupName?.let { append('\n').append("Group name: ").append(it) }
            ctx.nowMillis?.let { append('\n').append("Timestamp: ").append(it) }
            append('\n').append("[/system-reminder]")
        }

        fun defaultSnapshot(ctx: PromptContext): String = sessionSnapshot(ctx)

        fun toolsText(ctx: PromptContext, tools: List<ToolSpec> = ctx.tools): String {
            if (tools.isEmpty()) return "No tools are available to you right now. Do not invent one; answer with what you know, or say you cannot do it."
            return buildString {
                append("[Tools available to you]\n")
                tools.forEach { spec ->
                    append("- ").append(spec.name).append(": ").append(spec.description)
                    append('\n')
                }
            }.trimEnd()
        }

        fun rulesText(): String = ""

        fun skillsText(ctx: PromptContext): String {
            if (ctx.skills.isEmpty()) return ""
            return buildString {
                append("[Skills]\n")
                ctx.skills.forEach { skill ->
                    append("- ").append(skill.name).append(": ").append(skill.description).append('\n')
                }
            }.trimEnd()
        }
    }
}
