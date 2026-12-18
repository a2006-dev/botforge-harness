package com.botforge.harness.memory

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.SessionKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionScopeIdsTest {

    private val groupSession = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-42")
    private val privateSession = SessionKey("tg", "bot-2", ChatType.PRIVATE, "chat-7")

    @Test
    fun ofJoinsPlatformBotChatTypeAndChatId() {
        assertEquals("qq|bot-1|GROUP|chat-42", SessionScopeIds.of(groupSession))
        assertEquals("tg|bot-2|PRIVATE|chat-7", SessionScopeIds.of(privateSession))
    }

    @Test
    fun parseRoundTripsEveryChatType() {
        assertEquals(groupSession, SessionScopeIds.parse(SessionScopeIds.of(groupSession)))
        assertEquals(privateSession, SessionScopeIds.parse(SessionScopeIds.of(privateSession)))
        val parsed = SessionScopeIds.parse("qq|bot-1|GROUP|chat-42")
        assertEquals("qq", parsed?.platform)
        assertEquals("bot-1", parsed?.botAccountId)
        assertEquals(ChatType.GROUP, parsed?.chatType)
        assertEquals("chat-42", parsed?.chatId)
    }

    @Test
    fun parseRejectsWrongPartCount() {
        assertNull(SessionScopeIds.parse(""))
        assertNull(SessionScopeIds.parse("qq|bot-1|GROUP"))
        assertNull(SessionScopeIds.parse("qq|bot-1|GROUP|chat-42|extra"))
    }

    @Test
    fun parseRejectsUnknownChatType() {
        assertNull(SessionScopeIds.parse("qq|bot-1|group|chat-42"))
        assertNull(SessionScopeIds.parse("qq|bot-1|CHANNEL|chat-42"))
    }

    @Test
    fun parseRejectsEmptyPlatformBotOrChatId() {
        assertNull(SessionScopeIds.parse("|bot-1|GROUP|chat-42"))
        assertNull(SessionScopeIds.parse("qq||GROUP|chat-42"))
        assertNull(SessionScopeIds.parse("qq|bot-1|GROUP|"))
    }

    @Test
    fun escapeRoundTripsPercentAndPipe() {
        val tricky = SessionKey("qq", "bot|1", ChatType.GROUP, "chat|42%7C%25")
        val encoded = SessionScopeIds.of(tricky)
        assertEquals("qq|bot%7C1|GROUP|chat%7C42%257C%2525", encoded)
        assertEquals(tricky, SessionScopeIds.parse(encoded))
    }
}
