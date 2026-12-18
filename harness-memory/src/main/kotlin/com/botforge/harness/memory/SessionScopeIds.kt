package com.botforge.harness.memory

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.SessionKey

object SessionScopeIds {
    fun of(session: SessionKey): String =
        listOf(session.platform, session.botAccountId, session.chatType.name, session.chatId)
            .joinToString("|") { escape(it) }

    fun parse(raw: String): SessionKey? {
        val parts = raw.split('|')
        if (parts.size != 4) return null
        val chatType = ChatType.entries.firstOrNull { it.name == parts[2] } ?: return null
        val platform = unescape(parts[0])
        val botAccountId = unescape(parts[1])
        val chatId = unescape(parts[3])
        if (platform.isEmpty() || botAccountId.isEmpty() || chatId.isEmpty()) return null
        return SessionKey(platform, botAccountId, chatType, chatId)
    }

    private fun escape(part: String): String =
        part.replace("%", "%25").replace("|", "%7C")

    private fun unescape(part: String): String =
        part.replace("%7C", "|").replace("%25", "%")
}
