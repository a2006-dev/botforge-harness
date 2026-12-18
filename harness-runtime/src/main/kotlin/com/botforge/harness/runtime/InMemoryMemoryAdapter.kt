package com.botforge.harness.runtime

import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextBlock
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.ContextStatus
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

private const val USER_ROLE: String = "user"
private const val ASSISTANT_ROLE: String = "assistant"
private const val TOOL_ROLE: String = "tool"
private const val SYSTEM_ROLE: String = "system"
private const val SUMMARY_ROLE: String = "summary"
private const val ROLE_SEPARATOR: String = ": "
private const val MESSAGE_SEPARATOR: String = "\n\n"
private const val LINE_SEPARATOR: String = "\n"
private const val KEEP_RECENT_LINES: Int = 8
private const val COMPACTION_SUMMARY_PREFIX: String = "compacted messages: "

private data class StoredEntry(
    val role: String,
    val text: String,
    val callId: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
)

private fun renderEntryLines(entry: StoredEntry): List<String> {
    val lines = ArrayList<String>()
    when (entry.role) {
        USER_ROLE -> lines.add("$USER_ROLE$ROLE_SEPARATOR${entry.text}")
        ASSISTANT_ROLE -> {
            lines.add("$ASSISTANT_ROLE$ROLE_SEPARATOR${entry.text}")
            for (call in entry.toolCalls) {
                val arguments = HarnessJson.encode(call.arguments)
                lines.add("assistant_tool_call$ROLE_SEPARATOR${call.callId} ${call.name} $arguments")
            }
        }
        TOOL_ROLE -> lines.add("$TOOL_ROLE$ROLE_SEPARATOR${entry.text}")
        else -> lines.add(entry.text)
    }
    return lines
}

private fun renderEntry(entry: StoredEntry): String = renderEntryLines(entry).joinToString(LINE_SEPARATOR)

class InMemoryMemoryAdapter : MemoryAdapter {

    private val sessions = ConcurrentHashMap<SessionKey, CopyOnWriteArrayList<StoredEntry>>()

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit {
        record(session, StoredEntry(role = USER_ROLE, text = text))
    }

    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit {
        record(session, StoredEntry(role = ASSISTANT_ROLE, text = text))
    }

    override suspend fun appendAssistantToolCalls(
        session: SessionKey,
        text: String,
        toolCalls: List<ToolCall>,
        messageId: String,
    ): Unit {
        record(session, StoredEntry(role = ASSISTANT_ROLE, text = text, toolCalls = toolCalls.toList()))
    }

    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit {
        record(session, StoredEntry(role = TOOL_ROLE, text = result, callId = callId))
    }

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        val stored = entries(session)
        val initial = renderContext(request, stored, compactionTriggered = false, compactionApplied = false)
        val compactionTriggered = initial.contextUsage >= request.compactThreshold
        if (compactionTriggered && stored.size > KEEP_RECENT_LINES) {
            val compaction = compact(session)
            if (compaction.compacted) {
                return renderContext(
                    request,
                    entries(session),
                    compactionTriggered = true,
                    compactionApplied = true,
                )
            }
        }
        return renderContext(
            request,
            stored,
            compactionTriggered = compactionTriggered,
            compactionApplied = false,
        )
    }

    private fun renderContext(
        request: ContextRequest,
        stored: List<StoredEntry>,
        compactionTriggered: Boolean,
        compactionApplied: Boolean,
    ): ContextResult {
        val parts = mutableListOf<String>()
        val systemIncluded = request.systemPrompt.isNotBlank()
        if (systemIncluded) parts.add(request.systemPrompt)
        for (entry in stored) {
            parts.add(renderEntry(entry))
        }
        val renderedPrompt = parts.joinToString(MESSAGE_SEPARATOR)
        val totalTokens = estimateTokens(renderedPrompt)
        val contextUsage = if (request.modelContextWindow <= 0) {
            0.0
        } else {
            (totalTokens.toDouble() / request.modelContextWindow.toDouble()).coerceIn(0.0, 1.0)
        }
        val blocks = ArrayList<ContextBlock>()
        if (systemIncluded) {
            blocks.add(
                ContextBlock(
                    kind = SYSTEM_ROLE,
                    text = request.systemPrompt,
                    tokens = estimateTokens(request.systemPrompt),
                ),
            )
        }
        for (entry in stored) {
            val text = renderEntry(entry)
            blocks.add(
                ContextBlock(
                    kind = entryKind(entry),
                    text = text,
                    tokens = estimateTokens(text),
                ),
            )
        }
        return ContextResult(
            renderedPrompt = renderedPrompt,
            contextUsage = contextUsage,
            compactionTriggered = compactionTriggered,
            compactionApplied = compactionApplied,
            blocks = blocks,
            status = if (compactionTriggered) ContextStatus.TRIMMED else ContextStatus.OK,
            inputTokens = totalTokens,
        )
    }

    override suspend fun extractMemories(session: SessionKey): Unit = Unit

    override suspend fun compact(session: SessionKey): CompactionResult {
        var outcome: CompactionResult? = null
        sessions.compute(session) { _, existing ->
            if (existing == null) {
                outcome = CompactionResult(session = session, compacted = false)
                return@compute null
            }
            val storedEntries = existing.toList()
            if (storedEntries.size <= KEEP_RECENT_LINES) {
                outcome = CompactionResult(session = session, compacted = false)
                return@compute existing
            }
            val droppedCount = storedEntries.size - KEEP_RECENT_LINES
            val kept = storedEntries.subList(droppedCount, storedEntries.size)
            val summary = "$COMPACTION_SUMMARY_PREFIX$droppedCount"
            val nextEntries = ArrayList<StoredEntry>(kept.size + 1)
            nextEntries.add(StoredEntry(role = SUMMARY_ROLE, text = summary))
            nextEntries.addAll(kept)
            val tokensBefore = estimateTokens(storedEntries.joinToString(MESSAGE_SEPARATOR) { renderEntry(it) })
            val tokensAfter = estimateTokens(nextEntries.joinToString(MESSAGE_SEPARATOR) { renderEntry(it) })
            outcome = CompactionResult(
                session = session,
                compacted = true,
                summary = summary,
                usageBefore = tokensBefore.toDouble(),
                usageAfter = if (tokensAfter > tokensBefore) tokensBefore.toDouble() else tokensAfter.toDouble(),
            )
            CopyOnWriteArrayList<StoredEntry>(nextEntries)
        }
        return outcome ?: CompactionResult(session = session, compacted = false)
    }

    override suspend fun close(): Unit = Unit

    private fun entries(session: SessionKey): List<StoredEntry> = sessions[session]?.toList().orEmpty()

    private fun record(session: SessionKey, entry: StoredEntry) {
        sessions.computeIfAbsent(session) { CopyOnWriteArrayList<StoredEntry>() }.add(entry)
    }

    private fun entryKind(entry: StoredEntry): String {
        val role = entry.role
        return if (role == USER_ROLE || role == ASSISTANT_ROLE || role == TOOL_ROLE) role else SYSTEM_ROLE
    }

    private fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        val estimate = (text.length + 3) / 4
        return if (estimate < 1) 1 else estimate
    }
}
