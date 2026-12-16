package com.botforge.harness.adapters

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.OutboundMessage
import com.botforge.harness.core.QueueTicket
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SessionQueue
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeRuntime(
    private val result: RunResult,
    private val events: List<AgentEvent>,
) : AgentRuntime {
    val requests = mutableListOf<RunRequest>()

    override fun run(request: RunRequest): RunHandle {
        requests.add(request)
        return object : RunHandle {
            override val runId: String = "run-1"
            override val job: Job = Job()
            override suspend fun await(): RunResult = result
        }
    }

    override suspend fun cancel(runId: String): Boolean = false

    override fun observe(runId: String): Flow<AgentEvent> = events.asFlow()
}

private class FakeQueue(private val dropped: Boolean = false) : SessionQueue {
    val requests = mutableListOf<RunRequest>()

    override suspend fun enqueue(session: SessionKey, request: RunRequest): QueueTicket {
        requests.add(request)
        return QueueTicket(
            id = "ticket-1",
            session = session,
            request = request,
            position = 0,
            dropped = dropped,
        )
    }

    override fun depth(session: SessionKey): Int = 0
}

class AdapterRouterTest {
    private val session = SessionKey(
        platform = "loopback",
        botAccountId = "bot-1",
        chatType = ChatType.PRIVATE,
        chatId = "chat-1",
    )

    private val message = InboundMessage(
        session = session,
        messageId = "m-1",
        text = "ping",
        sender = UserIdentity(userId = "u-1", displayName = null),
    )

    @Test
    fun handleEnqueuesRunAndSendsCompletedReply() = runBlocking {
        val runtime = FakeRuntime(
            RunResult.Completed("final answer"),
            listOf(
                AgentEvent.MessageProduced("run-1", "partial"),
                AgentEvent.RunFinished("run-1", RunResult.Completed("final answer")),
            ),
        )
        val adapter = LoopbackAdapter()
        val queue = FakeQueue()
        val router = AdapterRouter(runtime, adapter, queue)
        assertTrue(router.handle(message))
        assertEquals(1, queue.requests.size)
        assertEquals(message, queue.requests.single().input)
        assertEquals(queue.requests.single(), runtime.requests.single())
        assertEquals(
            listOf(OutboundMessage(session = session, text = "final answer", replyToMessageId = "m-1")),
            adapter.sent(),
        )
    }

    @Test
    fun handleFallsBackToProducedTextWhenFinalTextIsBlank() = runBlocking {
        val runtime = FakeRuntime(
            RunResult.Completed("  "),
            listOf(
                AgentEvent.MessageProduced("run-1", "streamed "),
                AgentEvent.MessageProduced("run-1", "reply"),
                AgentEvent.RunFinished("run-1", RunResult.Completed("  ")),
            ),
        )
        val adapter = LoopbackAdapter()
        val router = AdapterRouter(runtime, adapter, FakeQueue())
        assertTrue(router.handle(message))
        assertEquals(
            listOf(OutboundMessage(session = session, text = "streamed reply", replyToMessageId = "m-1")),
            adapter.sent(),
        )
    }

    @Test
    fun handleReturnsFalseWhenTicketIsDropped() = runBlocking {
        val runtime = FakeRuntime(RunResult.Completed("ignored"), emptyList())
        val adapter = LoopbackAdapter()
        val router = AdapterRouter(runtime, adapter, FakeQueue(dropped = true))
        assertFalse(router.handle(message))
        assertTrue(runtime.requests.isEmpty())
        assertTrue(adapter.sent().isEmpty())
    }
}
