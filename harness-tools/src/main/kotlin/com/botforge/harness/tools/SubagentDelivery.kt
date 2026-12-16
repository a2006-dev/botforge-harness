package com.botforge.harness.tools

import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.SessionQueue
import com.botforge.harness.core.SubagentEvent
import com.botforge.harness.core.SubagentManager
import com.botforge.harness.core.SubagentState
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

class SubagentDelivery(
    private val manager: SubagentManager,
    private val sessionQueue: SessionQueue,
    private val runtime: AgentRuntime,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val deliveryUserId: String = "subagent-delivery",
) {

    fun start(handles: List<String>): List<Job> = handles.map { handle ->
        scope.launch {
            try {
                deliver(handle)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun deliver(handle: String) {
        val info = manager.list().firstOrNull { it.handle == handle } ?: return
        val finished = if (info.state != SubagentState.RUNNING) {
            SubagentEvent.Finished(handle, info.state, null)
        } else {
            manager.observe(handle).firstOrNull { it is SubagentEvent.Finished } as? SubagentEvent.Finished
                ?: return
        }
        val parent = info.session.copy(chatId = stripSubagent(info.session.chatId, handle))
        val report = "子代理 ${handle} 已完成，结果如下：\n" + (finished.output ?: finished.state.name)
        val request = RunRequest(
            session = parent,
            input = InboundMessage(
                session = parent,
                messageId = "subagent-$handle",
                text = report,
                sender = UserIdentity(userId = deliveryUserId, displayName = "子代理"),
            ),
            runId = "subagent-delivery-$handle",
        )
        val ticket = sessionQueue.enqueue(parent, request)
        if (!ticket.dropped) {
            runtime.run(ticket.request)
        }
    }

    private fun stripSubagent(chatId: String, handle: String): String {
        val suffix = "#subagent/$handle"
        val index = chatId.lastIndexOf(suffix)
        return if (index < 0) chatId else chatId.removeRange(index, index + suffix.length)
    }
}
