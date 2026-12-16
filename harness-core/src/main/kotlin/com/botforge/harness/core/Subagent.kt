package com.botforge.harness.core

import kotlinx.coroutines.flow.Flow

data class SubagentRequest(
    val task: String,
    val inheritsParentContext: Boolean = false,
    val maxTurns: Int = 8,
    val outputSchema: JsonSchema? = null,
    val background: Boolean = true,
)

enum class SubagentStopReason { COMPLETED, ABORTED, ERROR, MAX_TOKENS, REFUSAL }

sealed interface SubagentResult {
    data class Completed(val output: String, val structured: JsonSchema? = null) : SubagentResult
    data class Failed(val reason: String, val stopReason: SubagentStopReason) : SubagentResult
    data class Running(val handle: String) : SubagentResult
}

enum class SubagentState { RUNNING, COMPLETED, FAILED, CANCELLED }

data class SubagentInfo(
    val handle: String,
    val session: SessionKey,
    val task: String,
    val state: SubagentState,
    val startedAt: Long,
)

sealed interface SubagentEvent {
    data class Started(val handle: String, val session: SessionKey, val task: String) : SubagentEvent
    data class Progress(val handle: String, val note: String) : SubagentEvent
    data class Finished(val handle: String, val state: SubagentState, val output: String? = null) : SubagentEvent
}

interface SubagentManager {
    suspend fun spawn(request: SubagentRequest, parent: SessionKey, ctx: ToolContext): SubagentResult
    fun list(): List<SubagentInfo>
    suspend fun cancel(handle: String): Boolean
    fun observe(handle: String): Flow<SubagentEvent>
}
