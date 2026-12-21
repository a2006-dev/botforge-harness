package com.botforge.harness.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

const val EVENT_SCHEMA_VERSION: Int = 1

data class HarnessEventEnvelope(
    val schemaVersion: Int = EVENT_SCHEMA_VERSION,
    val runId: String,
    val sessionId: String,
    val seq: Long,
    val ts: Long,
    val type: String,
    val payload: JsonElement,
)

fun AgentEvent.toEnvelope(seq: Long, ts: Long, runId: String, sessionId: String): HarnessEventEnvelope {
    val (type, payload) = describe(this)
    return HarnessEventEnvelope(
        schemaVersion = EVENT_SCHEMA_VERSION,
        runId = runId,
        sessionId = sessionId,
        seq = seq,
        ts = ts,
        type = type,
        payload = payload,
    )
}

@Suppress("REDUNDANT_ELSE")
private fun describe(event: AgentEvent): Pair<String, JsonElement> = when (event) {
    is AgentEvent.RunStarted -> "run.started" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("session", sessionPayload(event.session))
    }
    is AgentEvent.ModelDelta -> "model.delta" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("text", JsonPrimitive(event.text))
    }
    is AgentEvent.ToolRequested -> "tool.requested" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("callId", JsonPrimitive(event.call.callId))
        put("toolName", JsonPrimitive(event.call.name))
        put("arguments", event.call.arguments)
    }
    is AgentEvent.ToolFinished -> "tool.finished" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("callId", JsonPrimitive(event.result.callId))
        put("kind", JsonPrimitive(toolResultKind(event.result)))
        put("content", JsonPrimitive(toolResultContent(event.result)))
    }
    is AgentEvent.MessageProduced -> "message.produced" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("text", JsonPrimitive(event.text))
    }
    is AgentEvent.RunFinished -> "run.finished" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("result", runResultPayload(event.result))
    }
    is AgentEvent.ContextCompacted -> "context.compacted" to buildJsonObject {
        put("before", JsonPrimitive(event.before))
        put("after", JsonPrimitive(event.after))
    }
    is AgentEvent.ApprovalAsked -> "approval.asked" to buildJsonObject {
        put("approvalId", JsonPrimitive(event.approvalId))
        put("toolName", JsonPrimitive(event.toolName))
    }
    is AgentEvent.ApprovalDecided -> "approval.decided" to buildJsonObject {
        put("approvalId", JsonPrimitive(event.approvalId))
        put("toolName", JsonPrimitive(event.toolName))
        put("outcome", JsonPrimitive(approvalOutcomeName(event.outcome)))
        put("approved", JsonPrimitive(event.outcome.isApproved))
    }
    is AgentEvent.MemoryInjected -> "memory.injected" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("memoryIds", JsonArray(event.memoryIds.map { JsonPrimitive(it) }))
        put("tokenCount", JsonPrimitive(event.tokenCount))
    }
    is AgentEvent.StateChanged -> "run.state_changed" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("state", JsonPrimitive(event.state.name))
    }
    else -> "event.unknown" to buildJsonObject {
        put("event", JsonPrimitive(event.toString()))
    }
}

private fun sessionPayload(session: SessionKey): JsonObject = buildJsonObject {
    put("platform", JsonPrimitive(session.platform))
    put("botAccountId", JsonPrimitive(session.botAccountId))
    put("chatType", JsonPrimitive(session.chatType.name))
    put("chatId", JsonPrimitive(session.chatId))
}

private fun approvalOutcomeName(outcome: ApprovalResult): String = when (outcome) {
    ApprovalResult.Allowed -> "allowed"
    ApprovalResult.AllowedOnce -> "allowed_once"
    ApprovalResult.Denied -> "denied"
    ApprovalResult.Cancelled -> "cancelled"
    ApprovalResult.Unavailable -> "unavailable"
    ApprovalResult.Timeout -> "timeout"
}

private fun toolResultKind(result: ToolResult): String = when (result) {
    is ToolResult.Success -> "success"
    is ToolResult.Failure -> "failure"
    is ToolResult.Progress -> "progress"
    is ToolResult.Denied -> "denied"
}

private fun toolResultContent(result: ToolResult): String = when (result) {
    is ToolResult.Success -> result.content
    is ToolResult.Failure -> result.error
    is ToolResult.Progress -> result.note
    is ToolResult.Denied -> result.reason
}

private fun runResultPayload(result: RunResult): JsonObject = when (result) {
    is RunResult.Completed -> buildJsonObject {
        put("kind", JsonPrimitive("completed"))
        put("finalText", JsonPrimitive(result.finalText))
        val measurement = result.tokenMeasurement
        if (measurement != null) {
            put(
                "tokenMeasurement",
                buildJsonObject {
                    put("inputTokens", JsonPrimitive(measurement.inputTokens))
                    put("outputTokens", JsonPrimitive(measurement.outputTokens))
                    put("totalTokens", JsonPrimitive(measurement.totalTokens))
                    put("estimated", JsonPrimitive(measurement.estimated))
                },
            )
        }
    }
    is RunResult.Cancelled -> buildJsonObject {
        put("kind", JsonPrimitive("cancelled"))
        put("reason", JsonPrimitive(result.reason))
    }
    is RunResult.Failed -> buildJsonObject {
        put("kind", JsonPrimitive("failed"))
        put("error", JsonPrimitive(result.error.toString()))
    }
    is RunResult.RequiresApproval -> buildJsonObject {
        put("kind", JsonPrimitive("requires_approval"))
        put("approvalId", JsonPrimitive(result.approval.id))
        put("toolName", JsonPrimitive(result.approval.toolName))
        put("prompt", JsonPrimitive(result.approval.prompt))
    }
}

class EventJournal(private val capacity: Int = 512) {

    private class SessionBuffer {
        var lastSeq: Long = 0
        val entries: ArrayDeque<HarnessEventEnvelope> = ArrayDeque()
    }

    private val lock = Any()
    private val sessions = LinkedHashMap<String, SessionBuffer>()
    private val limit: Int = if (capacity > 0) capacity else 1

    fun record(sessionId: String, runId: String, event: AgentEvent): HarnessEventEnvelope {
        synchronized(lock) {
            val buffer = sessions.getOrPut(sessionId) { SessionBuffer() }
            val seq = buffer.lastSeq + 1
            val envelope = event.toEnvelope(
                seq = seq,
                ts = System.currentTimeMillis(),
                runId = runId,
                sessionId = sessionId,
            )
            buffer.lastSeq = seq
            buffer.entries.addLast(envelope)
            while (buffer.entries.size > limit) {
                buffer.entries.removeFirst()
            }
            return envelope
        }
    }

    fun replay(sessionId: String, afterSeq: Long): List<HarnessEventEnvelope> {
        synchronized(lock) {
            val buffer = sessions[sessionId] ?: return emptyList()
            return buffer.entries.filter { it.seq > afterSeq }
        }
    }

    fun lastSeq(sessionId: String): Long {
        synchronized(lock) {
            return sessions[sessionId]?.lastSeq ?: 0L
        }
    }

    fun size(sessionId: String): Int {
        synchronized(lock) {
            return sessions[sessionId]?.entries?.size ?: 0
        }
    }
}
