package com.botforge.harness.adapters

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryMessageSourceTest {

    private val session = SessionKey(
        platform = "loopback",
        botAccountId = "bot-1",
        chatType = ChatType.PRIVATE,
        chatId = "chat-1",
    )

    private fun inbound(id: String, text: String) = InboundMessage(
        session = session,
        messageId = id,
        text = text,
        sender = UserIdentity(userId = "u-1", displayName = null),
    )

    @Test
    fun incomingEmitsSuppliedMessagesInOrderThenCompletes() = runBlocking {
        val messages = listOf(
            inbound("m-1", "first"),
            inbound("m-2", "second"),
            inbound("m-3", "third"),
        )
        val source = InMemoryMessageSource(messages)
        assertEquals(messages, source.incoming().toList())
    }
}
