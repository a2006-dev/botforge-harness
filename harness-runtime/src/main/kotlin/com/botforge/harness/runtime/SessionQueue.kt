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

    suspend fun discard(session: SessionKey, ticketId: String): Boolean =
        sessions[session]?.discard(ticketId) ?: false

    fun wasDropped(session: SessionKey, ticketId: String): Boolean =
        sessions[session]?.isDropped(ticketId) ?: false

    fun droppedReason(session: SessionKey, ticketId: String): String? =
        sessions[session]?.droppedReason(ticketId)

    private fun state(session: SessionKey): SessionState =
        sessions.computeIfAbsent(session) { SessionState(maxDepth) }

    private class SessionState(private val maxDepth: Int) {
        private val lock = Mutex()
        private val tickets = ArrayDeque<QueueTicket>()
        private val droppedIds = LinkedHashSet<String>()
        private val droppedReasons = LinkedHashMap<String, String>()

        suspend fun enqueue(session: SessionKey, request: RunRequest): QueueTicket = lock.withLock {
            val ticket = QueueTicket(
                id = request.runId,
                session = session,
                request = request,
                position = tickets.size + 1,
            )
            if (tickets.size >= maxDepth) {
                val evicted = tickets.removeFirst()
                droppedIds.add(evicted.id)
                droppedReasons[evicted.id] = "前面还有 ${tickets.size + 1} 条在排队，已丢弃最早的一条请求"
                tickets.addLast(ticket)
                return@withLock ticket.copy(position = tickets.size)
            }
            tickets.addLast(ticket)
            ticket
        }

        suspend fun poll(): QueueTicket? = lock.withLock { tickets.removeFirstOrNull() }

        suspend fun discard(ticketId: String): Boolean = lock.withLock {
            val target = tickets.firstOrNull { it.id == ticketId } ?: return@withLock false
            tickets.remove(target)
            droppedIds.add(ticketId)
            true
        }

        fun snapshotDepth(): Int = tickets.size

        fun isDropped(ticketId: String): Boolean = droppedIds.contains(ticketId)

        fun droppedReason(ticketId: String): String? = droppedReasons[ticketId]
    }
}

const val MAX_QUEUE_DEPTH: Int = 4
