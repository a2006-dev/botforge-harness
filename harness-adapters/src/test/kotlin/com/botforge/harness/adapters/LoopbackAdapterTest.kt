package com.botforge.harness.adapters

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.OutboundMessage
import com.botforge.harness.core.SessionKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LoopbackAdapterTest {

    private val session = SessionKey(
        platform = "loopback",
        botAccountId = "bot-1",
        chatType = ChatType.PRIVATE,
        chatId = "chat-1",
    )

    private val outbound = OutboundMessage(
        session = session,
        text = "hello",
        replyToMessageId = "m-1",
    )

    @Test
    fun exposesPlatformAndAvailability() {
        val adapter = LoopbackAdapter()
        assertEquals("loopback", adapter.platform)
        assertTrue(adapter.isAvailable())
        assertEquals("telegram", LoopbackAdapter("telegram").platform)
    }

    @Test
    fun sendEnqueuesMessageObservableThroughSent() = runBlocking {
        val adapter = LoopbackAdapter()
        assertTrue(adapter.send(outbound))
        assertEquals(listOf(outbound), adapter.sent())
    }

    @Test
    fun nextReceivesSentMessage() = runBlocking {
        val adapter = LoopbackAdapter()
        assertTrue(adapter.send(outbound))
        assertEquals(outbound, adapter.next())
    }
}
