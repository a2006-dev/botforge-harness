package com.botforge.harness.core

data class Attachment(
    val id: String,
    val kind: String,
    val uri: String,
    val mimeType: String? = null,
    val sha256: String? = null,
    val sizeBytes: Long? = null,
)

data class InboundMessage(
    val session: SessionKey,
    val messageId: String,
    val text: String,
    val sender: UserIdentity,
    val replyToMessageId: String? = null,
    val attachments: List<Attachment> = emptyList(),
)
