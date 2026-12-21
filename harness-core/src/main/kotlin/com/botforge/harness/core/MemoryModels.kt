package com.botforge.harness.core

data class ContextBlock(
    val kind: String,
    val text: String,
    val tokens: Int = 0,
)

enum class ContextStatus { OK, TRIMMED, BUDGET_INSUFFICIENT }

data class ContextResult(
    val renderedPrompt: String,
    val contextUsage: Double,
    val compactionTriggered: Boolean = false,
    val compactionApplied: Boolean = false,
    val blocks: List<ContextBlock> = emptyList(),
    val status: ContextStatus = ContextStatus.OK,
    val inputTokens: Int = 0,
    val injectedMemoryIds: List<String> = emptyList(),
)

data class ContextRequest(
    val session: SessionKey,
    val currentUserMessage: String,
    val systemPrompt: String,
    val toolDefinitions: List<String> = emptyList(),
    val modelContextWindow: Int = 0,
    val compactThreshold: Double = 0.60,
    val targetUsageAfterCompact: Double = 0.38,
    val keepRecentMessages: Int = 8,
    val currentUserMessageId: String? = null,
    val excludeMessageIds: Set<String> = emptySet(),
)

data class CompactionResult(
    val session: SessionKey,
    val compacted: Boolean,
    val summary: String? = null,
    val usageBefore: Double = 0.0,
    val usageAfter: Double = 0.0,
)
