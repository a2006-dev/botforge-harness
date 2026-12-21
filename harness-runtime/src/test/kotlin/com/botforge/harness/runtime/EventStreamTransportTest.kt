package com.botforge.harness.runtime

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.EVENT_SCHEMA_VERSION
import com.botforge.harness.core.EventJournal
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SpillStore
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import com.botforge.harness.core.toEnvelope
import com.botforge.harness.core.AgentEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.int
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val STREAM_REPLY: String = "stream reply"

private class StreamGateway : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(STREAM_REPLY))
        emit(ModelStreamEvent.Done)
    }
}

private class StreamMemory : MemoryAdapter {
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class StreamRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class StreamPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class StreamApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class StreamSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class EventStreamTransportTest {

    @Test
    fun parseResumeCursorPrefersLargerSource() {
        assertEquals(7L, parseResumeCursor("7", "?after_seq=3"))
        assertEquals(9L, parseResumeCursor("2", "after_seq=9&other=1"))
        assertEquals(0L, parseResumeCursor(null, null))
        assertEquals(0L, parseResumeCursor("abc", "after_seq=-4"))
        assertEquals(12L, parseResumeCursor(" 12 ", null))
    }

    @Test
    fun encodeProducesSingleSseFrameWithIdEventAndData() {
        val envelope = AgentEvent.ModelDelta("run-1", "hi").toEnvelope(
            seq = 5,
            ts = 1000L,
            runId = "run-1",
            sessionId = "sess-1",
        )
        val output = SseFrameEncoder().encode(envelope)
        assertTrue(output.startsWith("id: 5\nevent: model.delta\ndata: "), "unexpected head: $output")
        assertTrue(output.endsWith("\n\n"), "missing blank line terminator: $output")
        assertEquals(4, output.count { it == '\n' })
        val dataLine = output.lineSequence().first { it.startsWith("data: ") }.removePrefix("data: ")
        val parsed = Json.parseToJsonElement(dataLine).jsonObject
        assertEquals(5L, parsed.getValue("seq").jsonPrimitive.long)
        assertEquals("model.delta", parsed.getValue("type").jsonPrimitive.content)
        assertEquals(EVENT_SCHEMA_VERSION, parsed.getValue("schemaVersion").jsonPrimitive.int)
        assertEquals("run-1", parsed.getValue("runId").jsonPrimitive.content)
        assertEquals("sess-1", parsed.getValue("sessionId").jsonPrimitive.content)
        assertNotNull(parsed["payload"])
    }

    @Test
    fun replaySendsOnlyEventsAfterCursor() = runBlocking<Unit> {
        val memory = StreamMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = StreamGateway(),
            toolRegistry = StreamRegistry(),
            policyEngine = StreamPolicy(),
            approvalService = StreamApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = StreamSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            eventJournal = EventJournal(),
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-event-stream")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "stream me",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val outcome = assertNotNull(runtime.run(request).await() as? RunResult.Completed)
        assertEquals(STREAM_REPLY, outcome.finalText)
        val sessionId = DefaultAgentRuntime.sessionIdOf(session)
        val total = runtime.lastEventSeq(sessionId)
        assertTrue(total > 0L)
        val service = EventStreamService(runtime)
        val first = RecordingEventStreamChannel()
        val sent = service.replay(sessionId, 0L, first)
        assertEquals(total.toInt(), sent)
        assertEquals(sent, first.frames.size)
        assertTrue(first.closed)
        val ids = first.frames.map { eventStreamFrameId(it) }
        assertEquals((1L..total).toList(), ids)
        val replayCount = runtime.replayEvents(sessionId, 0L).size
        assertEquals(replayCount, sent)
        val tail = RecordingEventStreamChannel()
        val tailSent = service.replay(sessionId, total - 2L, tail)
        assertEquals(2, tailSent)
        assertEquals(listOf(total - 1L, total), tail.frames.map { eventStreamFrameId(it) })
    }

    @Test
    fun liveStreamStopsAtRunFinishedAndClosesChannel() = runBlocking<Unit> {
        val memory = StreamMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = StreamGateway(),
            toolRegistry = StreamRegistry(),
            policyEngine = StreamPolicy(),
            approvalService = StreamApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = StreamSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            eventJournal = EventJournal(),
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-live-stream")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "live stream",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val handle = runtime.run(request)
        val outcome = assertNotNull(handle.await() as? RunResult.Completed)
        assertEquals(STREAM_REPLY, outcome.finalText)
        val sessionId = DefaultAgentRuntime.sessionIdOf(session)
        val replayed = runtime.replayEvents(sessionId, 0L)
        assertTrue(replayed.any { it.runId == handle.runId && it.type == "run.finished" })
        val channel = RecordingEventStreamChannel()
        EventStreamService(runtime).stream(sessionId, 0L, channel, liveRunId = handle.runId)
        assertEquals(replayed.size, channel.frames.size)
        assertTrue(channel.closed)
        val types = channel.frames.map { eventStreamFrameEvent(it) }
        assertTrue(types.contains("run.started"), "missing run.started in $types")
        assertEquals("run.finished", types.last())
    }

    @Test
    fun sseEndpointDescriptionUsesRelativePathWithAfterSeq() {
        val memory = StreamMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = StreamGateway(),
            toolRegistry = StreamRegistry(),
            policyEngine = StreamPolicy(),
            approvalService = StreamApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = StreamSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            eventJournal = EventJournal(),
        )
        assertEquals(
            "/events/sessions/qq:bot-1:PRIVATE:chat-1?after_seq=4",
            EventStreamService(runtime).sseEndpointDescription("qq:bot-1:PRIVATE:chat-1", 4L),
        )
    }
}

private fun eventStreamFrameId(frame: String): Long =
    frame.lineSequence().first { it.startsWith("id: ") }.removePrefix("id: ").trim().toLong()

private fun eventStreamFrameEvent(frame: String): String =
    frame.lineSequence().first { it.startsWith("event: ") }.removePrefix("event: ").trim()
