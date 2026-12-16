package com.botforge.harness.runtime

import com.botforge.harness.core.QueueTicket
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SessionQueue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class DefaultSessionQueue(
    private val maxDepth: Int = MAX_QUEUE_DEPTH,
) : SessionQueue {

    private val sessions = ConcurrentHashMap<SessionKey, SessionState>()

    override suspend fun enqueue(session: SessionKey, request: RunRequest): QueueTicket =
        state(session).enqueue(session, request)

    override fun depth(session: SessionKey): Int = sessions[session]?.snapshotDepth() ?: 0

    suspend fun poll(session: SessionKey): QueueTicket? = sessions[session]?.poll()

    suspend fun discard(session: SessionKey, ticketId: String): Boolean {
        val state = sessions[session] ?: return false
        return state.discard(ticketId)
    }

    private fun state(session: SessionKey): SessionState =
        sessions.computeIfAbsent(session) { SessionState(maxDepth) }

    private class SessionState(private val maxDepth: Int) {
        private val lock = Mutex()
        private val tickets = ArrayDeque<QueueTicket>()
        private val droppedIds = LinkedHashSet<String>()

        suspend fun enqueue(session: SessionKey, request: RunRequest): QueueTicket = lock.withLock {
            val ticket = QueueTicket(
                id = request.runId,
                session = session,
                request = request,
                position = tickets.size + 1,
            )
            if (tickets.size >= maxDepth) {
                val dropped = tickets.removeFirst()
                droppedIds.add(dropped.id)
                val notice = "前面还有 ${tickets.size} 条在排队，已丢弃最早的一条请求"
                tickets.addLast(ticket.copy(position = tickets.size + 1))
                return@withLock ticket.copy(
                    position = tickets.size,
                    dropped = true,
                    droppedReason = notice,
                )
            }
            tickets.addLast(ticket)
            ticket
        }

        suspend fun poll(): QueueTicket? = lock.withLock { tickets.removeFirstOrNull() }

        suspend fun discard(ticketId: String): Boolean = lock.withLock {
            tickets.firstOrNull { it.id == ticketId }?.let { tickets.remove(it) } != null
        }

        fun snapshotDepth(): Int = tickets.size
    }
}

const val MAX_QUEUE_DEPTH: Int = 4
