package com.botforge.harness.runtime

import com.botforge.harness.core.QueueTicket
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SessionQueue
import kotlinx.coroutines.CompletableDeferred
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

    suspend fun claim(session: SessionKey, ticketId: String): Boolean =
        sessions[session]?.claim(ticketId) ?: false

    suspend fun release(session: SessionKey, ticketId: String) {
        sessions[session]?.release(ticketId)
    }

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
        private val waiters = LinkedHashMap<String, CompletableDeferred<Boolean>>()
        private var runningId: String? = null

        suspend fun enqueue(session: SessionKey, request: RunRequest): QueueTicket = lock.withLock {
            val present = tickets.firstOrNull { ticket -> ticket.id == request.runId }
            if (present != null) return@withLock present
            if (droppedIds.contains(request.runId)) {
                return@withLock QueueTicket(
                    id = request.runId,
                    session = session,
                    request = request,
                    position = 0,
                    dropped = true,
                    droppedReason = droppedReasons[request.runId],
                )
            }
            val ticket = QueueTicket(
                id = request.runId,
                session = session,
                request = request,
                position = tickets.size + 1,
            )
            tickets.addLast(ticket)
            if (tickets.size > maxDepth) evictOldestQueued()
            wakeFront()
            val kept = tickets.firstOrNull { queued -> queued.id == request.runId }
            if (kept != null) {
                kept.copy(position = tickets.size)
            } else {
                ticket.copy(position = 0, dropped = true, droppedReason = droppedReasons[request.runId])
            }
        }

        suspend fun poll(): QueueTicket? = lock.withLock {
            val removed = tickets.removeFirstOrNull()
            if (removed != null && runningId == removed.id) runningId = null
            wakeFront()
            removed
        }

        suspend fun claim(ticketId: String): Boolean {
            while (true) {
                var claimed = false
                var dropped = false
                val waiter: CompletableDeferred<Boolean>? = lock.withLock {
                    if (droppedIds.contains(ticketId)) {
                        waiters.remove(ticketId)
                        dropped = true
                        null
                    } else if (tickets.firstOrNull()?.id == ticketId) {
                        runningId = ticketId
                        waiters.remove(ticketId)
                        claimed = true
                        null
                    } else if (tickets.none { ticket -> ticket.id == ticketId }) {
                        claimed = true
                        null
                    } else {
                        waiters.getOrPut(ticketId) { CompletableDeferred() }
                    }
                }
                if (dropped) return false
                if (claimed) return true
                waiter?.await()
            }
        }

        suspend fun release(ticketId: String) {
            lock.withLock {
                val index = tickets.indexOfFirst { ticket -> ticket.id == ticketId }
                if (index >= 0) tickets.removeAt(index)
                if (runningId == ticketId) runningId = null
                waiters.remove(ticketId)
                wakeFront()
            }
        }

        suspend fun discard(ticketId: String): Boolean = lock.withLock {
            val index = tickets.indexOfFirst { ticket -> ticket.id == ticketId }
            if (index < 0) return@withLock false
            tickets.removeAt(index)
            if (runningId == ticketId) runningId = null
            droppedIds.add(ticketId)
            waiters.remove(ticketId)?.complete(false)
            wakeFront()
            true
        }

        fun snapshotDepth(): Int = tickets.size

        fun isDropped(ticketId: String): Boolean = droppedIds.contains(ticketId)

        fun droppedReason(ticketId: String): String? = droppedReasons[ticketId]

        private fun evictOldestQueued() {
            val victim = tickets.firstOrNull { ticket -> ticket.id != runningId } ?: return
            val index = tickets.indexOfFirst { ticket -> ticket.id == victim.id }
            if (index >= 0) tickets.removeAt(index)
            droppedIds.add(victim.id)
            droppedReasons[victim.id] = "前面还有 ${tickets.size} 条在排队，已丢弃最早的一条请求"
            waiters.remove(victim.id)?.complete(false)
        }

        private fun wakeFront() {
            val front = tickets.firstOrNull() ?: return
            waiters.remove(front.id)?.complete(true)
        }
    }
}

const val MAX_QUEUE_DEPTH: Int = 4
