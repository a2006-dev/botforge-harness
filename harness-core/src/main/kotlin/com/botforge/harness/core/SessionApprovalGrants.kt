package com.botforge.harness.core

import java.util.concurrent.ConcurrentHashMap

class SessionApprovalGrants {

    private val grants = ConcurrentHashMap<String, MutableSet<String>>()

    fun grant(sessionId: String, toolName: String) {
        grants.computeIfAbsent(sessionId) { ConcurrentHashMap.newKeySet<String>() }.add(toolName)
    }

    fun grant(session: SessionKey, toolName: String) {
        grant(sessionIdOf(session), toolName)
    }

    fun isGranted(sessionId: String, toolName: String): Boolean =
        grants[sessionId]?.contains(toolName) == true

    fun isGranted(session: SessionKey, toolName: String): Boolean =
        isGranted(sessionIdOf(session), toolName)

    fun revoke(sessionId: String) {
        grants.remove(sessionId)
    }

    fun revoke(session: SessionKey) {
        revoke(sessionIdOf(session))
    }

    fun revoke(sessionId: String, toolName: String) {
        grants[sessionId]?.remove(toolName)
    }

    fun grantedTools(sessionId: String): Set<String> =
        grants[sessionId]?.toSet() ?: emptySet()

    fun clear() {
        grants.clear()
    }

    companion object {
        val shared: SessionApprovalGrants = SessionApprovalGrants()

        fun sessionIdOf(session: SessionKey): String =
            listOf(session.platform, session.botAccountId, session.chatType.name, session.chatId)
                .joinToString("|") { it.replace("%", "%25").replace("|", "%7C") }
    }
}
