package com.botforge.harness.core

import kotlinx.coroutines.flow.Flow

enum class ToolEffect { READ, WRITE }

enum class PrivilegeTier { NORMAL, SHIZUKU, ROOT }

enum class RiskTier { READ_ONLY, REVERSIBLE_WRITE, DESTRUCTIVE_OR_EXTERNAL }

enum class ApprovalMode { INHERIT, EVERYONE, ADMIN, OWNER }

data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonSchema,
    val effect: ToolEffect = ToolEffect.READ,
    val approval: ApprovalMode = ApprovalMode.INHERIT,
    val tier: PrivilegeTier = PrivilegeTier.NORMAL,
    val outputSchema: JsonSchema? = null,
    val concurrencySafe: Boolean = false,
    val timeoutMs: Long = 30_000,
    val riskTier: RiskTier = RiskTier.READ_ONLY,
)

data class ToolContext(
    val session: SessionKey,
    val runId: String,
    val caller: UserIdentity,
)

interface ToolExecutor {
    val spec: ToolSpec
    fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult>
    fun validate(call: ToolCall): Validation = validateAgainstSchema(spec.parameters, call.arguments)
    val maxResultChars: Int get() = DEFAULT_MAX_RESULT_CHARS
}

interface ToolRegistry {
    fun register(spec: ToolSpec, executor: ToolExecutor)
    fun unregister(name: String)
    fun get(name: String): ToolExecutor?
    fun list(): List<ToolSpec>
}

interface ToolResultPruner {
    fun prune(content: String, budgetChars: Int): String
}

interface SpillStore {
    suspend fun spill(callId: String, content: String): String
}

const val DEFAULT_MAX_RESULT_CHARS: Int = 64_000
const val TOOL_RESULT_TRUNCATED_MARKER: String = "\n[工具结果过长，已截断]"
