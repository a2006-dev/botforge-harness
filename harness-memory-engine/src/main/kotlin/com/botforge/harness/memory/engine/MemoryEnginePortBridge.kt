package com.botforge.harness.memory.engine

import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.ToolCall
import com.botforge.harness.memory.MemoryCompactionResult
import com.botforge.harness.memory.MemoryContextBlock
import com.botforge.harness.memory.MemoryContextResult
import com.botforge.harness.memory.MemoryContextStatus
import com.botforge.harness.memory.MemoryEnginePort
import com.botforge.harness.memory.MemoryMessage
import com.botforge.harness.memory.MemoryMessageType
import com.botforge.harness.memory.MemoryRecord
import com.botforge.harness.memory.MemoryRole
import com.botforge.harness.memory.MessageRecord
import com.botforge.harness.memory.SessionScopeIds
import com.botforge.memory.ChatType as EngineChatType
import com.botforge.memory.CompactionStatus as EngineCompactionStatus
import com.botforge.memory.ContextBlock as EngineContextBlock
import com.botforge.memory.ContextBlockType
import com.botforge.memory.ContextRequest as EngineContextRequest
import com.botforge.memory.ContextResult as EngineContextResult
import com.botforge.memory.ContextStatus as EngineContextStatus
import com.botforge.memory.MemoryEngine
import com.botforge.memory.MemoryMessage as EngineMemoryMessage
import com.botforge.memory.MemoryRecord as EngineMemoryRecord
import com.botforge.memory.MessageRecord as EngineMessageRecord
import com.botforge.memory.MessageRole as EngineMessageRole
import com.botforge.memory.MessageType as EngineMessageType
import com.botforge.memory.SessionKey as EngineSessionKey
import com.botforge.memory.TokenBudget
import com.botforge.memory.TokenizerRegistry
import com.botforge.memory.formatMessageForPrompt
import kotlinx.serialization.decodeFromString

private const val MIN_COMPACT_THRESHOLD: Double = 0.1
private const val MAX_COMPACT_THRESHOLD: Double = 0.95
private const val TOOL_CALL_MESSAGE_ID_INFIX: String = ":tool_call:"
private const val TITLE_CONTENT_SEPARATOR: String = ": "
private const val TRUNCATION_NOTICE: String = "[历史已截断，仅保留最近消息]"
private const val MAX_HISTORY_FETCH: Int = 4000

class MemoryEnginePortBridge(
    private val engine: MemoryEngine,
    private val defaultModelId: String = DEFAULT_MODEL_ID,
    private val defaultContextWindow: Int = DEFAULT_CONTEXT_WINDOW,
    private val fallbackTruncation: Boolean = false,
    private val modelInvoker: GatewayModelInvoker? = null,
) : MemoryEnginePort {

    val modelFailureCount: Int get() = modelInvoker?.failureCount ?: 0

    override suspend fun appendMessage(sessionScopeId: String, message: MemoryMessage): MessageRecord {
        val session = sessionKeyOf(sessionScopeId)
        val stored = engine.appendMessage(
            session,
            EngineMemoryMessage(
                role = message.role.toEngineRole(),
                content = message.content,
                messageId = message.messageId,
                type = message.type.toEngineType(),
                toolName = message.toolName,
                toolCallId = message.toolCallId,
            ),
        )
        for (call in decodeToolCalls(message)) {
            engine.appendMessage(
                session,
                EngineMemoryMessage(
                    role = EngineMessageRole.ASSISTANT,
                    content = "",
                    messageId = toolCallMessageId(message.messageId, call.callId),
                    type = EngineMessageType.TOOL_CALL,
                    toolName = call.name,
                    toolCallId = call.callId,
                    toolArguments = HarnessJson.encode(call.arguments),
                ),
            )
        }
        return stored.toHarness(sessionScopeId)
    }

    override suspend fun buildContext(sessionScopeId: String, request: ContextRequest): MemoryContextResult {
        val engineRequest = EngineContextRequest(
            session = sessionKeyOf(sessionScopeId),
            currentUserMessage = request.currentUserMessage,
            systemPrompt = request.systemPrompt,
            toolDefinitions = request.toolDefinitions,
            modelContextWindow = request.modelContextWindow.takeIf { it > 0 } ?: defaultContextWindow,
            compactThreshold = request.compactThreshold.coerceIn(MIN_COMPACT_THRESHOLD, MAX_COMPACT_THRESHOLD),
            targetUsageAfterCompact = request.targetUsageAfterCompact,
            keepRecentMessages = request.keepRecentMessages,
            modelId = defaultModelId,
            currentUserMessageId = request.currentUserMessageId,
            excludeMessageIds = request.excludeMessageIds,
        )
        val result = engine.buildContext(engineRequest)
        val effective = if (fallbackTruncation && result.status == EngineContextStatus.BUDGET_INSUFFICIENT) {
            truncateFallback(engineRequest) ?: result
        } else result
        return effective.toHarness()
    }

    private suspend fun truncateFallback(request: EngineContextRequest): EngineContextResult? {
        val tokenizer = TokenizerRegistry.counterFor(DEFAULT_MODEL_ID)
        val window = request.effectiveContextWindow
        val reservedOut = request.maxOutputTokens.coerceIn(0, window / 2)
        val usable = (window - reservedOut).coerceAtLeast(0)
        val exclude = request.excludeMessageIds + listOfNotNull(request.currentUserMessageId)
        val keep = request.keepRecentMessages.coerceAtLeast(0)
        val history = engine.getMessages(request.session, 0L, MAX_HISTORY_FETCH)
            .filter { it.messageId !in exclude }
            .takeLast(keep)
        val blocks = ArrayList<EngineContextBlock>()
        if (request.systemPrompt.isNotBlank()) {
            blocks += EngineContextBlock(ContextBlockType.SYSTEM_PROMPT, request.systemPrompt, tokenizer.count(request.systemPrompt), listOf("system"))
        }
        if (history.isNotEmpty()) {
            val text = TRUNCATION_NOTICE + "\n" + history.joinToString("\n") { formatMessageForPrompt(it) }
            blocks += EngineContextBlock(ContextBlockType.RECENT_MESSAGES, text, tokenizer.count(text), history.map { it.messageId })
        }
        blocks += EngineContextBlock(ContextBlockType.CURRENT_USER_MESSAGE, request.currentUserMessage, tokenizer.count(request.currentUserMessage))
        val rendered = buildString {
            if (request.toolDefinitions.isNotEmpty()) {
                append("[TOOL_DEFINITIONS]\n")
                append(request.toolDefinitions.joinToString("\n"))
                append("\n\n")
            }
            append(blocks.joinToString("\n\n") { "[${it.type.name}]\n${it.text}" })
        }
        val estimated = tokenizer.count(rendered)
        if (estimated > usable) return null
        val systemTokens = tokenizer.count(request.systemPrompt)
        val toolTokens = request.toolDefinitions.sumOf { tokenizer.count(it) }
        val currentTokens = tokenizer.count(request.currentUserMessage)
        return EngineContextResult(
            session = request.session,
            blocks = blocks,
            renderedPrompt = rendered,
            estimatedRequestTokens = estimated,
            budget = TokenBudget(
                contextWindow = window,
                systemPromptTokens = systemTokens,
                toolDefinitionTokens = toolTokens,
                longTermMemoryTokens = 0,
                taskContextTokens = 0,
                currentUserTokens = currentTokens,
                reservedOutputTokens = reservedOut,
            ),
            contextUsage = estimated.toDouble() / usable.coerceAtLeast(1),
            activeSummaryVersion = null,
            coveredUntilMessageId = 0L,
            compactionTriggered = true,
            injectedMemoryIds = emptyList(),
            tokenizer = tokenizer.name,
            status = EngineContextStatus.TRIMMED,
            compactionApplied = false,
        )
    }

    override suspend fun extractMemories(sessionScopeId: String, modelId: String): List<MemoryRecord> =
        engine.extractMemories(sessionKeyOf(sessionScopeId), modelId).map { record ->
            MemoryRecord(
                id = record.memoryId,
                sessionScopeId = sessionScopeId,
                dedupKey = record.dedupKey,
                text = renderRecordText(record),
            )
        }

    override suspend fun compactContext(sessionScopeId: String): MemoryCompactionResult {
        val session = sessionKeyOf(sessionScopeId)
        val result = engine.compactContext(session)
        val compacted = result.status == EngineCompactionStatus.COMPACTED
        val summary = if (compacted) activeSummaryText(session) else null
        return MemoryCompactionResult(
            sessionScopeId = sessionScopeId,
            compacted = compacted,
            summary = summary,
            usageBefore = result.tokensBefore.toDouble(),
            usageAfter = result.tokensAfter.toDouble(),
        )
    }

    override suspend fun close() {
        engine.close()
    }

    private suspend fun activeSummaryText(session: EngineSessionKey): String? =
        runCatching { engine.getSummaryHistory(session).lastOrNull { it.isActive }?.renderedText }.getOrNull()

    private fun decodeToolCalls(message: MemoryMessage): List<ToolCall> {
        if (message.type != MemoryMessageType.TEXT) return emptyList()
        val raw = message.toolCallsJson?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { HarnessJson.default.decodeFromString<List<ToolCall>>(raw) }
            .getOrDefault(emptyList())
    }

    private fun toolCallMessageId(messageId: String, callId: String): String =
        messageId + TOOL_CALL_MESSAGE_ID_INFIX + callId

    private fun renderRecordText(record: EngineMemoryRecord): String {
        val title = record.title.trim()
        return if (title.isEmpty()) record.content else title + TITLE_CONTENT_SEPARATOR + record.content
    }

    private fun sessionKeyOf(sessionScopeId: String): EngineSessionKey {
        val session = SessionScopeIds.parse(sessionScopeId)
            ?: throw IllegalArgumentException("invalid session scope id: $sessionScopeId")
        return EngineSessionKey(
            platform = session.platform,
            botAccountId = session.botAccountId,
            chatType = EngineChatType.valueOf(session.chatType.name),
            chatId = session.chatId,
        )
    }

    private fun EngineMessageRecord.toHarness(sessionScopeId: String): MessageRecord =
        MessageRecord(
            id = id,
            messageId = messageId,
            sessionScopeId = sessionScopeId,
            role = role.toHarnessRole(),
            type = type.toHarnessType(),
            content = content,
            toolCallId = toolCallId,
        )

    private fun EngineContextResult.toHarness(): MemoryContextResult =
        MemoryContextResult(
            renderedPrompt = renderedPrompt,
            contextUsage = contextUsage,
            compactionTriggered = compactionTriggered,
            compactionApplied = compactionApplied,
            blocks = blocks.map { it.toHarness() },
            status = status.toHarnessStatus(),
            inputTokens = estimatedRequestTokens,
            injectedMemoryIds = injectedMemoryIds,
        )

    private fun EngineContextBlock.toHarness(): MemoryContextBlock =
        MemoryContextBlock(kind = type.name, text = text, tokens = tokenCount)

    companion object {
        const val DEFAULT_MODEL_ID: String = "default"
        const val DEFAULT_CONTEXT_WINDOW: Int = 8192

        private fun MemoryRole.toEngineRole(): EngineMessageRole = when (this) {
            MemoryRole.USER -> EngineMessageRole.USER
            MemoryRole.ASSISTANT -> EngineMessageRole.ASSISTANT
            MemoryRole.SYSTEM -> EngineMessageRole.SYSTEM
            MemoryRole.TOOL -> EngineMessageRole.TOOL
        }

        private fun MemoryMessageType.toEngineType(): EngineMessageType = when (this) {
            MemoryMessageType.TEXT -> EngineMessageType.TEXT
            MemoryMessageType.TOOL_CALL -> EngineMessageType.TOOL_CALL
            MemoryMessageType.TOOL_RESULT -> EngineMessageType.TOOL_RESULT
        }

        private fun EngineMessageRole.toHarnessRole(): MemoryRole = when (this) {
            EngineMessageRole.USER -> MemoryRole.USER
            EngineMessageRole.ASSISTANT -> MemoryRole.ASSISTANT
            EngineMessageRole.SYSTEM -> MemoryRole.SYSTEM
            EngineMessageRole.TOOL -> MemoryRole.TOOL
        }

        private fun EngineMessageType.toHarnessType(): MemoryMessageType = when (this) {
            EngineMessageType.TOOL_CALL -> MemoryMessageType.TOOL_CALL
            EngineMessageType.TOOL_RESULT -> MemoryMessageType.TOOL_RESULT
            EngineMessageType.TEXT, EngineMessageType.SYSTEM_EVENT -> MemoryMessageType.TEXT
        }

        private fun EngineContextStatus.toHarnessStatus(): MemoryContextStatus = when (this) {
            EngineContextStatus.OK -> MemoryContextStatus.OK
            EngineContextStatus.TRIMMED -> MemoryContextStatus.TRIMMED
            EngineContextStatus.BUDGET_INSUFFICIENT -> MemoryContextStatus.BUDGET_INSUFFICIENT
        }
    }
}
