package com.botforge.harness.adapters

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.ExternalAdapter
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.InboundMessageSource
import com.botforge.harness.core.OutboundMessage
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

class AdapterRouter(
    private val runtime: AgentRuntime,
    private val adapter: ExternalAdapter,
    private val sessionQueue: SessionQueue,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun handle(message: InboundMessage): Boolean {
        val ticket = sessionQueue.enqueue(
            message.session,
            RunRequest(session = message.session, input = message),
        )
        if (ticket.dropped) return false
        val runHandle = runtime.run(ticket.request)
        val produced = StringBuilder()
        val outcome = coroutineScope {
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                runtime.observe(runHandle.runId)
                    .takeWhile { event -> event !is AgentEvent.RunFinished }
                    .collect { event ->
                        if (event is AgentEvent.MessageProduced) {
                            produced.append(event.text)
                        }
                    }
            }
            try {
                runHandle.await()
            } finally {
                collector.cancel()
            }
        }
        if (outcome !is RunResult.Completed) return false
        val text = outcome.finalText.ifBlank { produced.toString() }
        return adapter.send(
            OutboundMessage(
                session = message.session,
                text = text,
                replyToMessageId = message.messageId,
            ),
        )
    }

    suspend fun pump(source: InboundMessageSource, scope: CoroutineScope) {
        val job = scope.launch {
            source.incoming().collect { message ->
                handle(message)
            }
        }
        job.join()
    }
}
