package com.botforge.harness.runtime

import com.botforge.harness.core.SessionHandle
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SessionManager
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap

class DefaultSessionHandle(
    override val session: SessionKey,
    override val mutex: Mutex,
) : SessionHandle

class DefaultSessionManager : SessionManager {

    private val registry = ConcurrentHashMap<SessionKey, SessionHandle>()

    override suspend fun open(session: SessionKey): SessionHandle =
        registry.computeIfAbsent(session) { DefaultSessionHandle(it, Mutex()) }

    override suspend fun close(session: SessionKey) {
        registry.remove(session)
    }

    override fun active(): List<SessionKey> = registry.keys.toList()

    fun isActive(session: SessionKey): Boolean = registry.containsKey(session)
}
