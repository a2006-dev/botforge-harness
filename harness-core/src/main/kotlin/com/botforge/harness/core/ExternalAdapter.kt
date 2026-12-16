package com.botforge.harness.core

import kotlinx.coroutines.flow.Flow

data class OutboundMessage(
    val session: SessionKey,
    val text: String,
    val replyToMessageId: String? = null,
    val channelId: String? = null,
)

interface ExternalAdapter {
    val platform: String
    suspend fun send(message: OutboundMessage): Boolean
    fun isAvailable(): Boolean
}

interface InboundMessageSource {
    fun incoming(): Flow<InboundMessage>
}
