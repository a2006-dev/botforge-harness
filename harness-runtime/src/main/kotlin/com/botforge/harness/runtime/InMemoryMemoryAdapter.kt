package com.botforge.harness.runtime

import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextBlock
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.ContextStatus
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.SessionKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class InMemoryMemoryAdapter : MemoryAdapter {

    private val sessions = ConcurrentHashMap<SessionKey, CopyOnWriteArrayList<String>>()

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit {
        record(session, USER_ROLE, text)
    }

    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit {
        record(session, ASSISTANT_ROLE, text)
    }

    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit {
        record(session, TOOL_ROLE, result)
    }

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult {
        val stored = messages(session)
        val parts = mutableListOf<String>()
        val systemIncluded = request.systemPrompt.isNotBlank()
        if (systemIncluded) parts.add(request.systemPrompt)
        parts.addAll(stored)
        val renderedPrompt = parts.joinToString(MESSAGE_SEPARATOR)
        val totalTokens = estimateTokens(renderedPrompt)
        val contextUsage = if (request.modelContextWindow <= 0) {
            0.0
        } else {
            (totalTokens.toDouble() / request.modelContextWindow.toDouble()).coerceIn(0.0, 1.0)
        }
        val compactionTriggered = contextUsage >= request.compactThreshold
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
        for (line in stored) {
            blocks.add(
                ContextBlock(
                    kind = lineKind(line),
                    text = line,
                    tokens = estimateTokens(line),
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

    override suspend fun extractMemories(session: SessionKey): Unit = Unit

    override suspend fun compact(session: SessionKey): CompactionResult {
        var outcome: CompactionResult? = null
        sessions.compute(session) { _, existing ->
            if (existing == null) {
                outcome = CompactionResult(session = session, compacted = false)
                return@compute null
            }
            val lines = existing.toList()
            if (lines.size <= KEEP_RECENT_LINES) {
                outcome = CompactionResult(session = session, compacted = false)
                return@compute existing
            }
            val droppedCount = lines.size - KEEP_RECENT_LINES
            val kept = lines.subList(droppedCount, lines.size)
            val summary = "$COMPACTION_SUMMARY_PREFIX$droppedCount"
            val nextLines = ArrayList<String>(kept.size + 1)
            nextLines.add(summary)
            nextLines.addAll(kept)
            val tokensBefore = estimateTokens(lines.joinToString(MESSAGE_SEPARATOR))
            val tokensAfter = estimateTokens(nextLines.joinToString(MESSAGE_SEPARATOR))
            outcome = CompactionResult(
                session = session,
                compacted = true,
                summary = summary,
                usageBefore = tokensBefore.toDouble(),
                usageAfter = if (tokensAfter > tokensBefore) tokensBefore.toDouble() else tokensAfter.toDouble(),
            )
            CopyOnWriteArrayList<String>(nextLines)
        }
        return outcome ?: CompactionResult(session = session, compacted = false)
    }

    override suspend fun close(): Unit = Unit

    private fun messages(session: SessionKey): List<String> = sessions[session]?.toList().orEmpty()

    private fun record(session: SessionKey, role: String, text: String) {
        sessions.computeIfAbsent(session) { CopyOnWriteArrayList<String>() }.add("$role: $text")
    }

    private fun lineKind(line: String): String {
        val index = line.indexOf(ROLE_SEPARATOR)
        if (index <= 0) return SYSTEM_ROLE
        val prefix = line.substring(0, index)
        return if (prefix == USER_ROLE || prefix == ASSISTANT_ROLE || prefix == TOOL_ROLE) prefix else SYSTEM_ROLE
    }

    private fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        val estimate = (text.length + 3) / 4
        return if (estimate < 1) 1 else estimate
    }

    private companion object {
        const val USER_ROLE: String = "user"
        const val ASSISTANT_ROLE: String = "assistant"
        const val TOOL_ROLE: String = "tool"
        const val SYSTEM_ROLE: String = "system"
        const val MESSAGE_KIND: String = "message"
        const val ROLE_SEPARATOR: String = ": "
        const val MESSAGE_SEPARATOR: String = "\n\n"
        const val KEEP_RECENT_LINES: Int = 8
        const val COMPACTION_SUMMARY_PREFIX: String = "compacted messages: "
    }
}
