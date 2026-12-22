package com.botforge.harness.adapters.qq

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.PlatformRole
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.UserIdentity
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class QqReplyScope { GROUP, C2C }

enum class QqReplyKind { MESSAGE, EVENT }

data class QqReplyTarget(
    val id: String,
    val kind: QqReplyKind,
    val scope: QqReplyScope,
    val channelId: String,
    val at: Long,
)

data class QqDecodedMessage(
    val session: SessionKey,
    val message: InboundMessage,
    val reply: QqReplyTarget,
    val eventType: String,
)

object QqEventDecoder {

    const val PLATFORM: String = "qq"
    const val GROUP_AT_MESSAGE_CREATE: String = "GROUP_AT_MESSAGE_CREATE"
    const val C2C_MESSAGE_CREATE: String = "C2C_MESSAGE_CREATE"

    private const val OP_DISPATCH = 0
    private const val EPOCH_MILLIS_THRESHOLD = 100_000_000_000L
    private val mention = Regex("<@!?[^>]*>")

    fun decode(
        payload: JsonObject,
        botAccountId: String,
        now: Long = System.currentTimeMillis(),
    ): QqDecodedMessage? {
        val op = (payload["op"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
        if (op != OP_DISPATCH) return null
        val eventType = payload.string("t") ?: return null
        val scope = when (eventType) {
            GROUP_AT_MESSAGE_CREATE -> QqReplyScope.GROUP
            C2C_MESSAGE_CREATE -> QqReplyScope.C2C
            else -> return null
        }
        val data = payload["d"] as? JsonObject ?: return null
        val messageId = data.string("id")?.takeIf { it.isNotBlank() } ?: return null
        val author = data["author"] as? JsonObject
        val channelId = when (scope) {
            QqReplyScope.GROUP -> data.string("group_openid")
            QqReplyScope.C2C -> data.string("user_openid") ?: author?.string("user_openid")
        }?.takeIf { it.isNotBlank() } ?: return null
        val senderId = when (scope) {
            QqReplyScope.GROUP -> author?.string("member_openid")
            QqReplyScope.C2C -> author?.string("user_openid")
        }?.takeIf { it.isNotBlank() }
            ?: author?.string("id")?.takeIf { it.isNotBlank() }
            ?: return null
        val text = stripMentions(data.string("content") ?: return null)
        if (text.isBlank()) return null
        val chatType = when (scope) {
            QqReplyScope.GROUP -> ChatType.GROUP
            QqReplyScope.C2C -> ChatType.PRIVATE
        }
        val session = SessionKey(
            platform = PLATFORM,
            botAccountId = botAccountId,
            chatType = chatType,
            chatId = channelId,
        )
        val sender = UserIdentity(
            userId = senderId,
            displayName = displayName(author),
            roles = roles(author),
            isOwner = false,
        )
        val at = timestampMillis(data, now)
        return QqDecodedMessage(
            session = session,
            message = InboundMessage(
                session = session,
                messageId = messageId,
                text = text,
                sender = sender,
                replyToMessageId = null,
                attachments = emptyList(),
            ),
            reply = QqReplyTarget(
                id = messageId,
                kind = QqReplyKind.MESSAGE,
                scope = scope,
                channelId = channelId,
                at = at,
            ),
            eventType = eventType,
        )
    }

    fun decodeRaw(
        text: String,
        botAccountId: String,
        now: Long = System.currentTimeMillis(),
    ): QqDecodedMessage? {
        val payload = runCatching { HarnessJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return null
        return decode(payload, botAccountId, now)
    }

    private fun stripMentions(content: String): String = mention.replace(content, "").trim()

    private fun displayName(author: JsonObject?): String? =
        author?.string("member_nickname")?.takeIf { it.isNotBlank() }
            ?: author?.string("username")?.takeIf { it.isNotBlank() }

    private fun roles(author: JsonObject?): Set<PlatformRole> =
        when (author?.string("member_role")) {
            "owner", "admin" -> setOf(PlatformRole.ADMIN)
            "member" -> setOf(PlatformRole.MEMBER)
            else -> emptySet()
        }

    private fun timestampMillis(data: JsonObject, now: Long): Long {
        val element = data["timestamp"] as? JsonPrimitive ?: return now
        if (element is JsonNull) return now
        val raw = element.content.trim()
        if (raw.isEmpty()) return now
        val rfc3339 = runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
        if (rfc3339 != null) return rfc3339
        val numeric = raw.toLongOrNull() ?: return now
        return if (numeric < EPOCH_MILLIS_THRESHOLD) numeric * 1000L else numeric
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
