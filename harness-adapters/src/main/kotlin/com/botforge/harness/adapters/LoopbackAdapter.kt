package com.botforge.harness.adapters

import com.botforge.harness.core.ExternalAdapter
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.InboundMessageSource
import com.botforge.harness.core.OutboundMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow

class LoopbackAdapter(
    override val platform: String = "loopback",
) : ExternalAdapter {

    private val channel = Channel<OutboundMessage>(Channel.UNLIMITED)

    override suspend fun send(message: OutboundMessage): Boolean {
        channel.send(message)
        return true
    }

    override fun isAvailable(): Boolean = true

    suspend fun next(): OutboundMessage? = channel.receiveCatching().getOrNull()

    fun sent(): List<OutboundMessage> {
        val drained = mutableListOf<OutboundMessage>()
        while (true) {
            val message = channel.tryReceive().getOrNull() ?: break
            drained.add(message)
        }
        return drained
    }
}

class InMemoryMessageSource(
    private val messages: List<InboundMessage>,
) : InboundMessageSource {
    override fun incoming(): Flow<InboundMessage> = messages.asFlow()
}
