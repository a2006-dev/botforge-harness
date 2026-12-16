package com.botforge.harness.memory

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.SessionKey

object SessionScopeIds {
    fun of(session: SessionKey): String =
        "${session.platform}|${session.botAccountId}|${session.chatType.name}|${session.chatId}"

    fun parse(raw: String): SessionKey? {
        val parts = raw.split('|')
        if (parts.size != 4) return null
        val chatType = ChatType.entries.firstOrNull { it.name == parts[2] } ?: return null
        if (parts[0].isEmpty() || parts[1].isEmpty() || parts[3].isEmpty()) return null
        return SessionKey(parts[0], parts[1], chatType, parts[3])
    }
}
