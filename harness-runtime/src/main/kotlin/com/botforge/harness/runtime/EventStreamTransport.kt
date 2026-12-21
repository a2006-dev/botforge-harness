package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.HarnessEventEnvelope
import com.botforge.harness.core.toEnvelope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private const val EVENT_STREAM_RUN_FINISHED: String = "run.finished"
private const val EVENT_STREAM_AFTER_SEQ_KEY: String = "after_seq"

data class EventStreamSubscription(
    val sessionId: String,
    val afterSeq: Long,
)

fun parseResumeCursor(lastEventIdHeader: String?, query: String?): Long {
    val headerSeq = lastEventIdHeader?.trim()?.toLongOrNull()
    val querySeq = eventStreamQuerySeqValue(query)
    val candidates = listOfNotNull(headerSeq, querySeq)
    if (candidates.isEmpty()) return 0L
    return candidates.max().coerceAtLeast(0L)
}

private fun eventStreamQuerySeqValue(query: String?): Long? {
    val raw = query?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val body = if (raw.startsWith("?")) raw.substring(1) else raw
    if (body.isEmpty()) return null
    for (pair in body.split("&")) {
        if (pair.isEmpty()) continue
        val separator = pair.indexOf('=')
        val key = if (separator >= 0) pair.substring(0, separator) else pair
        if (key != EVENT_STREAM_AFTER_SEQ_KEY) continue
        val value = if (separator >= 0) pair.substring(separator + 1) else ""
        val parsed = value.trim().toLongOrNull()
        if (parsed != null) return parsed
    }
    return null
}

class SseFrameEncoder {

    fun encode(envelope: HarnessEventEnvelope): String {
        val data = buildJsonObject {
            put("schemaVersion", JsonPrimitive(envelope.schemaVersion))
            put("runId", JsonPrimitive(envelope.runId))
            put("sessionId", JsonPrimitive(envelope.sessionId))
            put("seq", JsonPrimitive(envelope.seq))
            put("ts", JsonPrimitive(envelope.ts))
            put("type", JsonPrimitive(envelope.type))
            put("payload", envelope.payload)
        }
        val builder = StringBuilder()
        builder.append("id: ").append(envelope.seq).append('\n')
        builder.append("event: ").append(envelope.type).append('\n')
        builder.append("data: ").append(data.toString()).append('\n')
        builder.append('\n')
        return builder.toString()
    }
}

interface EventStreamChannel {
    suspend fun sendText(text: String)
    suspend fun close()
}

class RecordingEventStreamChannel : EventStreamChannel {

    private val lock = Any()
    private val buffer = mutableListOf<String>()

    @Volatile
    private var closedFlag: Boolean = false

    val frames: List<String>
        get() = synchronized(lock) { buffer.toList() }

    val closed: Boolean
        get() = closedFlag

    override suspend fun sendText(text: String) {
        synchronized(lock) { buffer.add(text) }
    }

    override suspend fun close() {
        closedFlag = true
    }
}

class EventStreamService(private val runtime: DefaultAgentRuntime) {

    private val encoder = SseFrameEncoder()

    suspend fun replay(sessionId: String, afterSeq: Long, channel: EventStreamChannel): Int {
        var sent = 0
        try {
            for (envelope in runtime.replayEvents(sessionId, afterSeq)) {
                channel.sendText(encoder.encode(envelope))
                sent += 1
            }
        } finally {
            channel.close()
        }
        return sent
    }

    suspend fun stream(
        sessionId: String,
        afterSeq: Long,
        channel: EventStreamChannel,
        liveRunId: String? = null,
    ) {
        var cursor = afterSeq
        try {
            val replayed = runtime.replayEvents(sessionId, afterSeq)
            for (envelope in replayed) {
                channel.sendText(encoder.encode(envelope))
                if (envelope.seq > cursor) cursor = envelope.seq
            }
            if (liveRunId == null) return
            val finishedInReplay = replayed.any { envelope ->
                envelope.runId == liveRunId &&
                    envelope.type == EVENT_STREAM_RUN_FINISHED &&
                    envelope.seq > afterSeq
            }
            if (finishedInReplay) return
            val journalSeq = runtime.lastEventSeq(sessionId)
            if (journalSeq > cursor) cursor = journalSeq
            runtime.observe(liveRunId)
                .onEach { event ->
                    cursor += 1
                    val envelope = event.toEnvelope(
                        seq = cursor,
                        ts = System.currentTimeMillis(),
                        runId = liveRunId,
                        sessionId = sessionId,
                    )
                    channel.sendText(encoder.encode(envelope))
                }
                .takeWhile { event -> event !is AgentEvent.RunFinished }
                .collect()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            channel.close()
        }
    }

    fun sseEndpointDescription(sessionId: String, afterSeq: Long): String {
        val path = sessionId.replace(" ", "%20")
        return "/events/sessions/$path?$EVENT_STREAM_AFTER_SEQ_KEY=$afterSeq"
    }
}
