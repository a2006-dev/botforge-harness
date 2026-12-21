package com.botforge.harness.runtime

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.DefaultSystemPromptBuilder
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
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val SSE_SERVER_REPLY: String = "hello"
private const val SSE_SERVER_READ_BUDGET_MS: Int = 5_000

private class SseServerGateway : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(SSE_SERVER_REPLY))
        emit(ModelStreamEvent.Done)
    }
}

private class SseServerMemory : MemoryAdapter {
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

private class SseServerRegistry : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? = null
    override fun list(): List<ToolSpec> = emptyList()
}

private class SseServerPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class SseServerApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class SseServerSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

private class SseServerFixture(
    val runtime: DefaultAgentRuntime,
    val service: EventStreamService,
)

class EventStreamServerTest {

    @Test
    fun serverStreamsJournalFramesForFinishedRun() = runBlocking<Unit> {
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-sse-server-1")
        val fixture = sseServerFixture(this)
        val sessionId = sseServerFinishedRun(fixture.runtime, session)
        val server = EventStreamServer(fixture.service, bindAddress = "127.0.0.1", port = 0)
        try {
            val port = server.start()
            assertTrue(port > 0, "server did not bind a port")
            val payload = sseServerExchange(port, "/events/sessions/$sessionId?after_seq=0")
            assertTrue(payload.contains("HTTP/1.1 200 OK"), "missing status line: $payload")
            assertTrue(payload.contains("Content-Type: text/event-stream"), "missing content type: $payload")
            assertTrue(payload.contains("event: run.started"), "missing run.started: $payload")
            assertTrue(payload.contains("event: run.finished"), "missing run.finished: $payload")
            val ids = sseServerFrameIds(payload)
            assertTrue(ids.isNotEmpty(), "no id lines in payload: $payload")
            assertEquals(ids.sorted(), ids, "ids not strictly increasing: $ids")
            assertEquals(ids.distinct(), ids, "ids repeated: $ids")
        } finally {
            server.stop()
        }
    }

    @Test
    fun resumeCursorSkipsAlreadySeenFrames() = runBlocking<Unit> {
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-sse-server-2")
        val fixture = sseServerFixture(this)
        val sessionId = sseServerFinishedRun(fixture.runtime, session)
        val server = EventStreamServer(fixture.service, bindAddress = "127.0.0.1", port = 0)
        try {
            val port = server.start()
            val payload = sseServerExchange(port, "/events/sessions/$sessionId?after_seq=1")
            val ids = sseServerFrameIds(payload)
            assertTrue(ids.isNotEmpty(), "no frames after cursor: $payload")
            assertTrue(!ids.contains(1L), "frame 1 replayed despite cursor: $ids")
            assertTrue(ids.any { it >= 2L }, "no frame beyond cursor: $ids")
        } finally {
            server.stop()
        }
    }

    @Test
    fun unknownPathReturns404() = runBlocking<Unit> {
        val fixture = sseServerFixture(this)
        val server = EventStreamServer(fixture.service, bindAddress = "127.0.0.1", port = 0)
        try {
            val port = server.start()
            val payload = sseServerExchange(port, "/nope")
            assertTrue(payload.startsWith("HTTP/1.1 404"), "unexpected response: $payload")
        } finally {
            server.stop()
        }
    }

    @Test
    fun endpointForMatchesStreamRoute() {
        val fixture = sseServerFixture(null)
        val server = EventStreamServer(fixture.service, bindAddress = "127.0.0.1", port = 0)
        assertEquals(0, server.boundPort)
        val endpoint = server.endpointFor("qq:bot-1:PRIVATE:chat-1", 7L)
        assertTrue(endpoint.contains("/events/sessions/"), "unexpected endpoint: $endpoint")
        assertTrue(endpoint.contains("after_seq=7"), "unexpected endpoint: $endpoint")
    }
}

private fun sseServerFixture(scope: CoroutineScope?): SseServerFixture {
    val memory = SseServerMemory()
    val runtime = DefaultAgentRuntime(
        modelGateway = SseServerGateway(),
        toolRegistry = SseServerRegistry(),
        policyEngine = SseServerPolicy(),
        approvalService = SseServerApproval(),
        memoryAdapter = memory,
        contextManager = DefaultContextManager(memory),
        systemPromptBuilder = DefaultSystemPromptBuilder(),
        tokenMeter = DefaultTokenMeter(),
        resultPruner = DefaultToolResultPruner(),
        spillStore = SseServerSpill(),
        sessionQueue = DefaultSessionQueue(),
        sessionManager = DefaultSessionManager(),
        scope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO),
        eventJournal = EventJournal(),
    )
    return SseServerFixture(runtime = runtime, service = EventStreamService(runtime))
}

private suspend fun sseServerFinishedRun(runtime: DefaultAgentRuntime, session: SessionKey): String {
    val request = RunRequest(
        session = session,
        input = InboundMessage(
            session = session,
            messageId = "m1",
            text = "stream over socket",
            sender = UserIdentity("u1", "Alice"),
        ),
    )
    val outcome = assertNotNull(runtime.run(request).await() as? RunResult.Completed)
    assertEquals(SSE_SERVER_REPLY, outcome.finalText)
    val sessionId = DefaultAgentRuntime.sessionIdOf(session)
    assertTrue(runtime.lastEventSeq(sessionId) > 0L, "journal recorded no events")
    return sessionId
}

private fun sseServerExchange(port: Int, path: String): String {
    val socket = Socket("127.0.0.1", port)
    socket.soTimeout = SSE_SERVER_READ_BUDGET_MS
    try {
        val output = socket.getOutputStream()
        output.write("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.UTF_8))
        output.flush()
        val input = socket.getInputStream()
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        val deadline = System.currentTimeMillis() + SSE_SERVER_READ_BUDGET_MS
        while (System.currentTimeMillis() < deadline) {
            val read = try {
                input.read(chunk)
            } catch (timeout: SocketTimeoutException) {
                break
            }
            if (read < 0) break
            buffer.write(chunk, 0, read)
        }
        return buffer.toByteArray().toString(Charsets.UTF_8)
    } finally {
        runCatching { socket.close() }
    }
}

private fun sseServerFrameIds(payload: String): List<Long> =
    payload.lineSequence()
        .filter { it.startsWith("id: ") }
        .mapNotNull { it.removePrefix("id: ").trim().toLongOrNull() }
        .toList()
