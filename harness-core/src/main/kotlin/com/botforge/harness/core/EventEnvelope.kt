package com.botforge.harness.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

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
    is AgentEvent.BudgetWarning -> "budget.warning" to buildJsonObject {
        put("runId", JsonPrimitive(event.runId))
        put("kind", JsonPrimitive(event.kind))
        put("used", JsonPrimitive(event.used))
        put("limit", JsonPrimitive(event.limit))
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

fun HarnessEventEnvelope.toAgentEvent(): AgentEvent? = when (type) {
    "run.started" -> runCatching {
        val body = payload.jsonObject
        AgentEvent.RunStarted(
            body.string("runId"),
            sessionFrom(body.getValue("session").jsonObject),
        )
    }.getOrNull()
    "model.delta" -> runCatching {
        val body = payload.jsonObject
        AgentEvent.ModelDelta(body.string("runId"), body.string("text"))
    }.getOrNull()
    "tool.requested" -> runCatching {
        val body = payload.jsonObject
        val call = ToolCall(
            callId = body.string("callId"),
            name = body.string("toolName"),
            arguments = body.getValue("arguments").jsonObject,
        )
        AgentEvent.ToolRequested(body.string("runId"), call)
    }.getOrNull()
    "tool.finished" -> runCatching {
        val body = payload.jsonObject
        val result = toolResultFrom(
            callId = body.string("callId"),
            kind = body.string("kind"),
            content = body.string("content"),
        )
        AgentEvent.ToolFinished(body.string("runId"), result)
    }.getOrNull()
    "message.produced" -> runCatching {
        val body = payload.jsonObject
        AgentEvent.MessageProduced(body.string("runId"), body.string("text"))
    }.getOrNull()
    "run.finished" -> runCatching {
        val body = payload.jsonObject
        val runId = body.string("runId")
        runResultFrom(body.getValue("result").jsonObject)?.let { result ->
            AgentEvent.RunFinished(runId, result)
        }
    }.getOrNull()
    "context.compacted" -> runCatching {
        val body = payload.jsonObject
        AgentEvent.ContextCompacted(body.int("before"), body.int("after"))
    }.getOrNull()
    "approval.asked" -> runCatching {
        val body = payload.jsonObject
        AgentEvent.ApprovalAsked(body.string("approvalId"), body.string("toolName"))
    }.getOrNull()
    "approval.decided" -> runCatching {
        val body = payload.jsonObject
        val approvalId = body.string("approvalId")
        val toolName = body.string("toolName")
        approvalOutcomeFrom(body.string("outcome"))?.let { outcome ->
            AgentEvent.ApprovalDecided(approvalId, toolName, outcome)
        }
    }.getOrNull()
    "memory.injected" -> runCatching {
        val body = payload.jsonObject
        val memoryIds = body.getValue("memoryIds").jsonArray.map { it.jsonPrimitive.content }
        AgentEvent.MemoryInjected(body.string("runId"), memoryIds, body.int("tokenCount"))
    }.getOrNull()
    "run.state_changed" -> runCatching {
        val body = payload.jsonObject
        val runId = body.string("runId")
        val stateName = body.string("state")
        TurnState.entries.firstOrNull { it.name == stateName }?.let { state ->
            AgentEvent.StateChanged(runId, state)
        }
    }.getOrNull()
    "budget.warning" -> runCatching {
        val body = payload.jsonObject
        AgentEvent.BudgetWarning(
            runId = body.string("runId"),
            kind = body.string("kind"),
            used = body.getValue("used").jsonPrimitive.content.toLong(),
            limit = body.getValue("limit").jsonPrimitive.content.toLong(),
        )
    }.getOrNull()
    else -> null
}

private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

private fun JsonObject.int(key: String): Int =
    getValue(key).jsonPrimitive.intOrNull ?: throw IllegalArgumentException("payload field is not an int: $key")

private fun JsonObject.boolean(key: String): Boolean =
    getValue(key).jsonPrimitive.booleanOrNull ?: throw IllegalArgumentException("payload field is not a boolean: $key")

private fun sessionFrom(session: JsonObject): SessionKey {
    val chatTypeName = session.string("chatType")
    val chatType = ChatType.entries.firstOrNull { it.name == chatTypeName }
        ?: throw IllegalArgumentException("unknown chat type: $chatTypeName")
    return SessionKey(
        platform = session.string("platform"),
        botAccountId = session.string("botAccountId"),
        chatType = chatType,
        chatId = session.string("chatId"),
    )
}

private fun toolResultFrom(callId: String, kind: String, content: String): ToolResult = when (kind) {
    "success" -> ToolResult.Success(callId, content)
    "failure" -> ToolResult.Failure(callId, content)
    "progress" -> ToolResult.Progress(callId, content)
    "denied" -> ToolResult.Denied(callId, content)
    else -> throw IllegalArgumentException("unknown tool result kind: $kind")
}

private fun runResultFrom(result: JsonObject): RunResult? = when (val kind = result.string("kind")) {
    "completed" -> RunResult.Completed(
        finalText = result.string("finalText"),
        tokenMeasurement = (result["tokenMeasurement"] as? JsonObject)?.let { encoded ->
            TokenMeasurement(
                inputTokens = encoded.int("inputTokens"),
                outputTokens = encoded.int("outputTokens"),
                totalTokens = encoded.int("totalTokens"),
                estimated = encoded.boolean("estimated"),
            )
        },
    )
    "cancelled" -> RunResult.Cancelled(result.string("reason"))
    "failed" -> RunResult.Failed(RuntimeException(result.string("error")))
    "requires_approval" -> null
    else -> throw IllegalArgumentException("unknown run result kind: $kind")
}

private fun approvalOutcomeFrom(name: String): ApprovalResult? = when (name) {
    "allowed" -> ApprovalResult.Allowed
    "allowed_once" -> ApprovalResult.AllowedOnce
    "denied" -> ApprovalResult.Denied
    "cancelled" -> ApprovalResult.Cancelled
    "unavailable" -> ApprovalResult.Unavailable
    "timeout" -> ApprovalResult.Timeout
    else -> null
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
