package com.botforge.harness.android.store

import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextBlock
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.ContextStatus
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import kotlinx.coroutines.CancellationException

private const val USER_ROLE: String = "user"
private const val ASSISTANT_ROLE: String = "assistant"
private const val TOOL_ROLE: String = "tool"
private const val SYSTEM_ROLE: String = "system"
private const val DEFAULT_KEEP_RECENT_MESSAGES: Int = 8
private const val COMPACTION_SUMMARY_MESSAGE_ID: String = "compaction-summary"
private const val SUMMARY_CHAR_LIMIT: Int = 1000
private const val MESSAGE_SEPARATOR: String = "\n\n"
private const val LINE_SEPARATOR: String = "\n"
private const val MEMORY_BLOCK_KIND: String = "memory"
private const val MEMORY_BLOCK_HEADER: String = "长期记忆："
private const val MEMORY_LINE_PREFIX: String = "- "
private const val MEMORY_RECORD_PREFIX: String = "用户提到："
private const val MEMORY_RECORD_CHAR_LIMIT: Int = 200
private const val MEMORY_READ_LIMIT: Int = 50

fun renderMemoryMessageLines(message: StoredMemoryMessage): List<String> {
    val lines = ArrayList<String>()
    when (message.role) {
        USER_ROLE -> lines.add("user: ${message.text}")
        ASSISTANT_ROLE -> {
            lines.add("assistant: ${message.text}")
            for (call in message.toolCalls) {
                val arguments = HarnessJson.encode(call.arguments)
                lines.add("assistant_tool_call: ${call.callId} ${call.name} $arguments")
            }
        }
        TOOL_ROLE -> {
            val callId = message.toolCallId ?: message.messageId
            lines.add("tool_result: $callId ${message.text}")
        }
        else -> lines.add("${message.role}: ${message.text}")
    }
    return lines
}

private fun estimateMemoryTokens(text: String): Int {
    if (text.isBlank()) return 0
    val estimate = (text.length + 3) / 4
    return if (estimate < 1) 1 else estimate
}

private fun renderMemoryMessageParts(messages: List<StoredMemoryMessage>): List<String> {
    val parts = ArrayList<String>(messages.size)
    for (message in messages) {
        parts.add(renderMemoryMessageLines(message).joinToString(LINE_SEPARATOR))
    }
    return parts
}

private fun estimateTranscriptTokens(messages: List<StoredMemoryMessage>): Int =
    estimateMemoryTokens(renderMemoryMessageParts(messages).joinToString(MESSAGE_SEPARATOR))

private fun buildCompactionSummary(dropped: List<StoredMemoryMessage>): String {
    val lines = ArrayList<String>()
    for (message in dropped) {
        lines.addAll(renderMemoryMessageLines(message))
    }
    val joined = lines.joinToString(LINE_SEPARATOR)
    val truncated = if (joined.length > SUMMARY_CHAR_LIMIT) joined.substring(0, SUMMARY_CHAR_LIMIT) else joined
    val header = "compacted ${dropped.size} messages"
    return if (truncated.isEmpty()) header else header + LINE_SEPARATOR + truncated
}

private fun buildCompactionResult(
    session: SessionKey,
    messages: List<StoredMemoryMessage>,
    keepRecent: Int,
): CompactionResult {
    if (messages.size <= keepRecent) {
        return CompactionResult(session = session, compacted = false)
    }
    val droppedCount = messages.size - keepRecent
    val dropped = messages.subList(0, droppedCount)
    val kept = messages.subList(droppedCount, messages.size)
    val usageBefore = estimateTranscriptTokens(messages).toDouble()
    val usageAfter = estimateTranscriptTokens(kept).toDouble()
    return CompactionResult(
        session = session,
        compacted = true,
        summary = buildCompactionSummary(dropped),
        usageBefore = usageBefore,
        usageAfter = if (usageAfter > usageBefore) usageBefore else usageAfter,
    )
}

private fun buildMemoryRecordText(userMessages: List<StoredMemoryMessage>): String {
    val texts = ArrayList<String>(userMessages.size)
    for (message in userMessages) {
        val trimmed = message.text.trim()
        if (trimmed.isNotEmpty()) texts.add(trimmed)
    }
    if (texts.isEmpty()) return ""
    val joined = texts.joinToString("；")
    val clipped = if (joined.length > MEMORY_RECORD_CHAR_LIMIT) {
        joined.substring(0, MEMORY_RECORD_CHAR_LIMIT)
    } else {
        joined
    }
    return MEMORY_RECORD_PREFIX + clipped
}

private fun memoryDedupKey(session: SessionKey, text: String): String =
    SessionKeyCodec.encode(session) + "|" + text.hashCode().toString()

private fun renderMemoryBlock(memories: List<StoredMemoryRecord>): String {
    val lines = ArrayList<String>(memories.size + 1)
    lines.add(MEMORY_BLOCK_HEADER)
    for (memory in memories) {
        lines.add(MEMORY_LINE_PREFIX + memory.text)
    }
    return lines.joinToString(LINE_SEPARATOR)
}

class PersistentMemoryAdapter(
    private val store: MemoryMessageStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : MemoryAdapter {

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String) {
        store.append(StoredMemoryMessage(session, messageId, USER_ROLE, text, null, clock()))
    }

    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String) {
        store.append(StoredMemoryMessage(session, messageId, ASSISTANT_ROLE, text, null, clock()))
    }

    override suspend fun appendAssistantToolCalls(
        session: SessionKey,
        text: String,
        toolCalls: List<ToolCall>,
        messageId: String,
    ) {
        store.append(
            StoredMemoryMessage(
                session = session,
                messageId = messageId,
                role = ASSISTANT_ROLE,
                text = text,
                toolCallId = null,
                createdAt = clock(),
                toolCalls = toolCalls,
            ),
        )
    }

    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String) {
        store.append(StoredMemoryMessage(session, callId, TOOL_ROLE, result, callId, clock()))
    }

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        val messages = store.read(session)
        val memories = store.readMemories(session, MEMORY_READ_LIMIT)
        val parts = mutableListOf<String>()
        val systemPromptIncluded = request.systemPrompt.isNotBlank()
        if (systemPromptIncluded) parts.add(request.systemPrompt)
        parts.addAll(renderMemoryMessageParts(messages))
        val memoryBlock = if (memories.isEmpty()) null else renderMemoryBlock(memories)
        if (memoryBlock != null) parts.add(memoryBlock)
        val renderedPrompt = parts.joinToString(MESSAGE_SEPARATOR)
        val totalTokens = estimateMemoryTokens(renderedPrompt)
        val contextUsage = if (request.modelContextWindow <= 0) {
            0.0
        } else {
            (totalTokens.toDouble() / request.modelContextWindow.toDouble()).coerceIn(0.0, 1.0)
        }
        val compactionTriggered = contextUsage >= request.compactThreshold
        val blocks = ArrayList<ContextBlock>()
        if (systemPromptIncluded) {
            blocks.add(
                ContextBlock(
                    kind = SYSTEM_ROLE,
                    text = request.systemPrompt,
                    tokens = estimateMemoryTokens(request.systemPrompt),
                ),
            )
        }
        for (message in messages) {
            val text = renderMemoryMessageLines(message).joinToString(LINE_SEPARATOR)
            blocks.add(ContextBlock(kind = message.role, text = text, tokens = estimateMemoryTokens(text)))
        }
        if (memoryBlock != null) {
            blocks.add(
                ContextBlock(
                    kind = MEMORY_BLOCK_KIND,
                    text = memoryBlock,
                    tokens = estimateMemoryTokens(memoryBlock),
                ),
            )
        }
        return ContextResult(
            renderedPrompt = renderedPrompt,
            contextUsage = contextUsage,
            compactionTriggered = compactionTriggered,
            blocks = blocks,
            status = if (compactionTriggered) ContextStatus.TRIMMED else ContextStatus.OK,
            inputTokens = totalTokens,
        )
    }

    override suspend fun extractMemories(session: SessionKey) {
        val outcome = runCatching {
            val messages = store.read(session)
            if (messages.isEmpty()) return@runCatching
            val userMessages = messages.filter { it.role == USER_ROLE }
            val text = buildMemoryRecordText(userMessages)
            if (text.isEmpty()) return@runCatching
            store.appendMemory(
                StoredMemoryRecord(
                    session = session,
                    dedupKey = memoryDedupKey(session, text),
                    text = text,
                    createdAt = clock(),
                ),
            )
        }
        outcome.exceptionOrNull()?.let { error ->
            if (error is CancellationException) throw error
        }
    }

    override suspend fun compact(session: SessionKey): CompactionResult {
        val result = buildCompactionResult(session, store.read(session), DEFAULT_KEEP_RECENT_MESSAGES)
        if (!result.compacted) return result
        return try {
            store.deleteOldest(session, DEFAULT_KEEP_RECENT_MESSAGES)
            store.append(
                StoredMemoryMessage(
                    session = session,
                    messageId = COMPACTION_SUMMARY_MESSAGE_ID,
                    role = SYSTEM_ROLE,
                    text = result.summary ?: "",
                    toolCallId = null,
                    createdAt = clock(),
                    toolCalls = emptyList(),
                ),
            )
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            CompactionResult(session = session, compacted = false)
        }
    }

    override suspend fun close() {
        store.closeStore()
    }
}
