package com.botforge.harness.memory

import com.botforge.harness.core.ContextBlock
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.ContextStatus
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.SessionKey

enum class MemoryRole { USER, ASSISTANT, SYSTEM, TOOL }

enum class MemoryMessageType { TEXT, TOOL_CALL, TOOL_RESULT }

data class MemoryMessage(
    val messageId: String,
    val role: MemoryRole,
    val type: MemoryMessageType = MemoryMessageType.TEXT,
    val content: String = "",
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolCallsJson: String? = null,
)

data class MessageRecord(
    val id: Long,
    val messageId: String,
    val sessionScopeId: String,
    val role: MemoryRole,
    val type: MemoryMessageType,
    val content: String,
    val toolCallId: String? = null,
)

data class MemoryRecord(
    val id: String,
    val sessionScopeId: String,
    val dedupKey: String,
    val text: String,
)

data class MemoryContextBlock(
    val kind: String,
    val text: String,
    val tokens: Int = 0,
)

data class MemoryContextResult(
    val renderedPrompt: String,
    val contextUsage: Double,
    val compactionTriggered: Boolean = false,
    val compactionApplied: Boolean = false,
    val blocks: List<MemoryContextBlock> = emptyList(),
    val status: MemoryContextStatus = MemoryContextStatus.OK,
    val inputTokens: Int = 0,
    val injectedMemoryIds: List<String> = emptyList(),
)

enum class MemoryContextStatus { OK, TRIMMED, BUDGET_INSUFFICIENT }

data class MemoryCompactionResult(
    val sessionScopeId: String,
    val compacted: Boolean,
    val summary: String? = null,
    val usageBefore: Double = 0.0,
    val usageAfter: Double = 0.0,
)

interface MemoryEnginePort {
    suspend fun appendMessage(
        sessionScopeId: String,
        message: MemoryMessage,
    ): MessageRecord

    suspend fun buildContext(
        sessionScopeId: String,
        request: ContextRequest,
    ): MemoryContextResult

    suspend fun extractMemories(
        sessionScopeId: String,
        modelId: String = "default",
    ): List<MemoryRecord>

    suspend fun compactContext(sessionScopeId: String): MemoryCompactionResult

    suspend fun close()
}

internal fun MemoryContextResult.toContextResult(): ContextResult =
    ContextResult(
        renderedPrompt = renderedPrompt,
        contextUsage = contextUsage,
        compactionTriggered = compactionTriggered,
        compactionApplied = compactionApplied,
        blocks = blocks.map { ContextBlock(it.kind, it.text, it.tokens) },
        status = status.toContextStatus(),
        inputTokens = inputTokens,
        injectedMemoryIds = injectedMemoryIds,
    )

internal fun MemoryContextStatus.toContextStatus(): ContextStatus = when (this) {
    MemoryContextStatus.OK -> ContextStatus.OK
    MemoryContextStatus.TRIMMED -> ContextStatus.TRIMMED
    MemoryContextStatus.BUDGET_INSUFFICIENT -> ContextStatus.BUDGET_INSUFFICIENT
}

internal fun MemoryCompactionResult.toCompactionResult(session: SessionKey): CompactionResult =
    CompactionResult(
        session = session,
        compacted = compacted,
        summary = summary,
        usageBefore = usageBefore,
        usageAfter = usageAfter,
    )
