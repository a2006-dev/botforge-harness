package com.botforge.harness.core

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow

interface AgentRuntime {
    fun run(request: RunRequest): RunHandle
    suspend fun cancel(runId: String): Boolean
    fun observe(runId: String): Flow<AgentEvent>
}

data class RunRequest(
    val session: SessionKey,
    val input: InboundMessage,
    val runId: String = newRunId(),
    val systemPrompt: String? = null,
    val maxTurns: Int = 32,
)

interface RunHandle {
    val runId: String
    val job: Job
    suspend fun await(): RunResult
}

sealed interface RunResult {
    data class Completed(val finalText: String, val tokenMeasurement: TokenMeasurement? = null) : RunResult
    data class Cancelled(val reason: String) : RunResult
    data class Failed(val error: Throwable) : RunResult
    data class RequiresApproval(val approval: ApprovalRequest) : RunResult
}

sealed interface AgentEvent {
    data class RunStarted(val runId: String, val session: SessionKey) : AgentEvent
    data class ModelDelta(val runId: String, val text: String) : AgentEvent
    data class ToolRequested(val runId: String, val call: ToolCall) : AgentEvent
    data class ToolFinished(val runId: String, val result: ToolResult) : AgentEvent
    data class MessageProduced(val runId: String, val text: String) : AgentEvent
    data class RunFinished(val runId: String, val result: RunResult) : AgentEvent
    data class ContextCompacted(val before: Int, val after: Int) : AgentEvent
    data class ApprovalAsked(val approvalId: String, val toolName: String) : AgentEvent
    data class ApprovalDecided(val approvalId: String, val toolName: String, val outcome: ApprovalResult) : AgentEvent
    data class StateChanged(val runId: String, val state: TurnState) : AgentEvent
    data class MemoryInjected(val runId: String, val memoryIds: List<String>, val tokenCount: Int = 0) : AgentEvent
    data class BudgetWarning(val runId: String, val kind: String, val used: Long, val limit: Long) : AgentEvent
}

fun interface AgentEventSink {
    fun onRunEvents(runId: String, events: Flow<AgentEvent>)
}
