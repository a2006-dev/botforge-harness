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
import com.botforge.harness.core.JsonSchema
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
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val SSE_RESUME_TOOL: String = "echo"
private const val SSE_RESUME_CALL_ID: String = "c1"
private const val SSE_RESUME_REPLY: String = "resumed after disconnect"
private const val SSE_RESUME_READ_BUDGET_MS: Int = 5_000
private const val SSE_RESUME_TOOL_REQUESTED_EVENT: String = "event: tool.requested"
private val SSE_RESUME_ARGS: JsonObject = JsonObject(mapOf("x" to JsonPrimitive(1)))

private class SseResumeGateway : ModelGateway {

    private val turn = AtomicInteger(0)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        if (turn.getAndIncrement() == 0) {
            emit(ModelStreamEvent.ToolCallComplete(ToolCall(SSE_RESUME_CALL_ID, SSE_RESUME_TOOL, SSE_RESUME_ARGS)))
        } else {
            emit(ModelStreamEvent.TextDelta(SSE_RESUME_REPLY))
        }
        emit(ModelStreamEvent.Done)
    }
}

private class SseResumeMemory : MemoryAdapter {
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

private class SseResumeExecutor(private val counter: AtomicInteger) : ToolExecutor {

    override val spec: ToolSpec =
        ToolSpec(name = SSE_RESUME_TOOL, description = "echo the x argument", parameters = JsonSchema.empty)

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        counter.incrementAndGet()
        emit(ToolResult.Success(call.callId, call.argumentInt("x")?.toString() ?: ""))
    }
}

private class SseResumeRegistry(private val executor: ToolExecutor) : ToolRegistry {
    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit
    override fun unregister(name: String): Unit = Unit
    override fun get(name: String): ToolExecutor? =
        if (name == executor.spec.name) executor else null
    override fun list(): List<ToolSpec> = listOf(executor.spec)
}

private class SseResumePolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class SseResumeApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class SseResumeSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class SseResumeE2ETest {

    @Test
    fun reconnectMidToolCallResumesWithoutLossOrDuplication() = runBlocking<Unit> {
        val memory = SseResumeMemory()
        val executions = AtomicInteger(0)
        val runtime = DefaultAgentRuntime(
            modelGateway = SseResumeGateway(),
            toolRegistry = SseResumeRegistry(SseResumeExecutor(executions)),
            policyEngine = SseResumePolicy(),
            approvalService = SseResumeApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = SseResumeSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            eventJournal = EventJournal(),
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-sse-resume-e2e")
        val request = RunRequest(
            session = session,
            input = InboundMessage(
                session = session,
                messageId = "m1",
                text = "echo 1 and summarize",
                sender = UserIdentity("u1", "Alice"),
            ),
        )
        val outcome = assertNotNull(runtime.run(request).await() as? RunResult.Completed)
        assertEquals(SSE_RESUME_REPLY, outcome.finalText)
        assertEquals(1, executions.get(), "tool should have executed exactly once")
        val sessionId = DefaultAgentRuntime.sessionIdOf(session)
        val journal = runtime.replayEvents(sessionId, 0L)
        assertTrue(journal.isNotEmpty(), "journal recorded no events")
        val full = journal.map { it.seq }
        assertEquals((1L..full.last()).toList(), full, "journal sequence is not contiguous")
        val server = EventStreamServer(EventStreamService(runtime), bindAddress = "127.0.0.1", port = 0)
        try {
            val port = server.start()
            assertTrue(port > 0, "server did not bind a port")
            val headPayload = sseResumeRead(port, "/events/sessions/$sessionId?after_seq=0") { text ->
                text.contains(SSE_RESUME_TOOL_REQUESTED_EVENT) && text.endsWith("\n\n")
            }
            assertTrue(headPayload.contains("HTTP/1.1 200 OK"), "missing status line: $headPayload")
            val headIds = sseResumeFrameIds(headPayload)
            assertTrue(headIds.isNotEmpty(), "no frames before disconnect: $headPayload")
            assertTrue(
                headPayload.contains(SSE_RESUME_TOOL_REQUESTED_EVENT),
                "disconnect did not land mid tool call: $headPayload",
            )
            assertTrue(
                !headPayload.contains("event: tool.finished"),
                "head stream should stop before tool.finished: $headPayload",
            )
            val cursor = headIds.last()
            assertTrue(headIds == (1L..cursor).toList(), "head frames are not a contiguous prefix: $headIds")
            val tailPayload = sseResumeRead(port, "/events/sessions/$sessionId?after_seq=$cursor") { false }
            val tailIds = sseResumeFrameIds(tailPayload)
            assertTrue(tailIds.isNotEmpty(), "no frames after reconnect: $tailPayload")
            assertTrue(tailIds.contains(cursor + 1L), "resume skipped frame ${cursor + 1}: $tailIds")
            assertEquals(tailIds.sorted(), tailIds, "tail frames not ordered: $tailIds")
            assertEquals(tailIds.distinct(), tailIds, "tail frames repeated: $tailIds")
            assertTrue(tailIds.none { it in headIds }, "resume replayed frames already delivered: $tailIds")
            assertTrue(
                tailPayload.contains("event: tool.finished"),
                "tail stream missing tool.finished: $tailPayload",
            )
            assertTrue(
                tailPayload.contains("event: run.finished"),
                "tail stream missing run.finished: $tailPayload",
            )
            val merged = headIds + tailIds
            assertEquals(merged.distinct(), merged, "reconnect produced duplicate frames: $merged")
            assertEquals(full, merged, "reconnect produced a gap or reordered frames: $merged")
            assertEquals(full.size, merged.size, "reconnect changed the frame count: $merged")
        } finally {
            server.stop()
        }
    }
}

private fun sseResumeRead(port: Int, path: String, stopWhen: (String) -> Boolean): String {
    val socket = Socket("127.0.0.1", port)
    socket.soTimeout = SSE_RESUME_READ_BUDGET_MS
    try {
        val output = socket.getOutputStream()
        output.write("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.UTF_8))
        output.flush()
        val input = socket.getInputStream()
        val buffer = ByteArrayOutputStream()
        val single = ByteArray(1)
        val deadline = System.currentTimeMillis() + SSE_RESUME_READ_BUDGET_MS
        while (System.currentTimeMillis() < deadline) {
            val read = try {
                input.read(single)
            } catch (timeout: SocketTimeoutException) {
                break
            }
            if (read < 0) break
            buffer.write(single, 0, read)
            if (stopWhen(buffer.toByteArray().toString(Charsets.UTF_8))) break
        }
        return buffer.toByteArray().toString(Charsets.UTF_8)
    } finally {
        runCatching { socket.close() }
    }
}

private fun sseResumeFrameIds(payload: String): List<Long> =
    payload.lineSequence()
        .filter { it.startsWith("id: ") }
        .mapNotNull { it.removePrefix("id: ").trim().toLongOrNull() }
        .toList()
