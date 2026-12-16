package com.botforge.harness.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex

interface SessionManager {
    suspend fun open(session: SessionKey): SessionHandle
    suspend fun close(session: SessionKey)
    fun active(): List<SessionKey>
}

interface SessionHandle {
    val session: SessionKey
    val mutex: Mutex
}

interface SessionQueue {
    suspend fun enqueue(session: SessionKey, request: RunRequest): QueueTicket
    fun depth(session: SessionKey): Int
}

data class QueueTicket(
    val id: String,
    val session: SessionKey,
    val request: RunRequest,
    val position: Int,
    val dropped: Boolean = false,
    val droppedReason: String? = null,
)
