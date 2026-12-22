package com.botforge.harness.adapters.qq

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.PlatformRole
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QqEventDecoderTest {

    private val botAccountId = "bot-qq-1"

    private fun groupPayload(
        content: String = "<@!10086> hello",
        memberNickname: String? = "群昵称",
        username: String? = "全局昵称",
        memberRole: String? = "admin",
        timestamp: String = "2026-12-22T10:00:00+08:00",
    ): JsonObject {
        val author = buildJsonObject {
            put("id", "author-1")
            put("member_openid", "member-1")
            put("union_openid", "union-1")
            if (username != null) put("username", username)
            if (memberNickname != null) put("member_nickname", memberNickname)
            if (memberRole != null) put("member_role", memberRole)
            put("bot", false)
        }
        val data = buildJsonObject {
            put("id", "msg-1")
            put("content", content)
            put("timestamp", timestamp)
            put("group_openid", "group-1")
            put("author", author)
            put("attachments", JsonArray(emptyList()))
        }
        return buildJsonObject {
            put("op", 0)
            put("s", 42)
            put("t", "GROUP_AT_MESSAGE_CREATE")
            put("id", "event-1")
            put("d", data)
        }
    }

    private fun c2cPayload(
        content: String = "hi",
        timestamp: String = "2026-12-22T02:00:00Z",
    ): JsonObject {
        val author = buildJsonObject {
            put("id", "author-2")
            put("user_openid", "user-1")
            put("union_openid", "union-2")
            put("username", "私聊昵称")
        }
        val data = buildJsonObject {
            put("id", "msg-2")
            put("content", content)
            put("timestamp", timestamp)
            put("author", author)
        }
        return buildJsonObject {
            put("op", 0)
            put("s", 43)
            put("t", "C2C_MESSAGE_CREATE")
            put("id", "event-2")
            put("d", data)
        }
    }

    @Test
    fun decodesGroupMessageIntoGroupSession() {
        val decoded = QqEventDecoder.decode(groupPayload(), botAccountId, now = 1_000L)
        assertNotNull(decoded)
        assertEquals(ChatType.GROUP, decoded.session.chatType)
        assertEquals("qq", decoded.session.platform)
        assertEquals(botAccountId, decoded.session.botAccountId)
        assertEquals("group-1", decoded.session.chatId)
        assertEquals("GROUP_AT_MESSAGE_CREATE", decoded.eventType)
        assertEquals("member-1", decoded.message.sender.userId)
        assertEquals("群昵称", decoded.message.sender.displayName)
        assertEquals(setOf(PlatformRole.ADMIN), decoded.message.sender.roles)
        assertFalse(decoded.message.sender.isOwner)
        assertEquals("hello", decoded.message.text)
        assertEquals("msg-1", decoded.message.messageId)
        assertNull(decoded.message.replyToMessageId)
        assertTrue(decoded.message.attachments.isEmpty())
        assertEquals("msg-1", decoded.reply.id)
        assertEquals(QqReplyKind.MESSAGE, decoded.reply.kind)
        assertEquals(QqReplyScope.GROUP, decoded.reply.scope)
        assertEquals("group-1", decoded.reply.channelId)
    }

    @Test
    fun fallsBackToUsernameThenNullForDisplayName() {
        val withUsername = QqEventDecoder.decode(groupPayload(memberNickname = null), botAccountId)
        assertNotNull(withUsername)
        assertEquals("全局昵称", withUsername.message.sender.displayName)
        val withoutBoth = QqEventDecoder.decode(
            groupPayload(memberNickname = null, username = null),
            botAccountId,
        )
        assertNotNull(withoutBoth)
        assertNull(withoutBoth.message.sender.displayName)
    }

    @Test
    fun groupOwnerBecomesAdminButNeverOwner() {
        val decoded = QqEventDecoder.decode(groupPayload(memberRole = "owner"), botAccountId)
        assertNotNull(decoded)
        assertEquals(setOf(PlatformRole.ADMIN), decoded.message.sender.roles)
        assertFalse(decoded.message.sender.isOwner)
        assertFalse(PlatformRole.OWNER in decoded.message.sender.roles)
    }

    @Test
    fun plainMemberRoleYieldsMember() {
        val decoded = QqEventDecoder.decode(groupPayload(memberRole = "member"), botAccountId)
        assertNotNull(decoded)
        assertEquals(setOf(PlatformRole.MEMBER), decoded.message.sender.roles)
    }

    @Test
    fun stripsMentionMarkup() {
        val decoded = QqEventDecoder.decode(
            groupPayload(content = "<@!10086> 你好 <@all> 世界"),
            botAccountId,
        )
        assertNotNull(decoded)
        assertEquals("你好  世界", decoded.message.text)
    }

    @Test
    fun decodesC2cMessageIntoPrivateSession() {
        val decoded = QqEventDecoder.decode(c2cPayload(), botAccountId)
        assertNotNull(decoded)
        assertEquals(ChatType.PRIVATE, decoded.session.chatType)
        assertEquals("user-1", decoded.session.chatId)
        assertEquals("user-1", decoded.message.sender.userId)
        assertEquals("私聊昵称", decoded.message.sender.displayName)
        assertTrue(decoded.message.sender.roles.isEmpty())
        assertEquals(QqReplyScope.C2C, decoded.reply.scope)
        assertEquals("user-1", decoded.reply.channelId)
        assertEquals("msg-2", decoded.reply.id)
    }

    @Test
    fun returnsNullForHeartbeatAck() {
        val payload = buildJsonObject {
            put("op", 11)
            put("d", JsonNull)
        }
        assertNull(QqEventDecoder.decode(payload, botAccountId))
    }

    @Test
    fun returnsNullForBlankContent() {
        assertNull(QqEventDecoder.decode(groupPayload(content = "   "), botAccountId))
        assertNull(QqEventDecoder.decode(groupPayload(content = "<@!10086>"), botAccountId))
    }

    @Test
    fun returnsNullForUnknownEventType() {
        val payload = buildJsonObject {
            put("op", 0)
            put("t", "AT_MESSAGE_CREATE")
            put("d", buildJsonObject { put("id", "msg-9") })
        }
        assertNull(QqEventDecoder.decode(payload, botAccountId))
    }

    @Test
    fun returnsNullForMissingDataObject() {
        val payload = buildJsonObject {
            put("op", 0)
            put("t", "GROUP_AT_MESSAGE_CREATE")
        }
        assertNull(QqEventDecoder.decode(payload, botAccountId))
    }

    @Test
    fun returnsNullWhenRawTextIsUnparsable() {
        assertNull(QqEventDecoder.decodeRaw("not json", botAccountId))
    }

    @Test
    fun decodeRawParsesGroupMessage() {
        val decoded = QqEventDecoder.decodeRaw(HarnessJson.encode(groupPayload()), botAccountId)
        assertNotNull(decoded)
        assertEquals("group-1", decoded.session.chatId)
    }

    @Test
    fun convertsEpochSecondsAndMillisTimestamps() {
        val seconds = QqEventDecoder.decode(groupPayload(timestamp = "1700000000"), botAccountId)
        assertNotNull(seconds)
        assertEquals(1_700_000_000_000L, seconds.reply.at)
        val millis = QqEventDecoder.decode(groupPayload(timestamp = "1700000000000"), botAccountId)
        assertNotNull(millis)
        assertEquals(1_700_000_000_000L, millis.reply.at)
    }

    @Test
    fun parsesRfc3339AndFallsBackToNow() {
        val zulu = QqEventDecoder.decode(c2cPayload(timestamp = "2026-12-22T02:00:00Z"), botAccountId)
        assertNotNull(zulu)
        assertEquals(1_797_904_800_000L, zulu.reply.at)
        val offset = QqEventDecoder.decode(
            groupPayload(timestamp = "2026-12-22T10:00:00+08:00"),
            botAccountId,
        )
        assertNotNull(offset)
        assertEquals(1_797_904_800_000L, offset.reply.at)
        val fallback = QqEventDecoder.decode(groupPayload(timestamp = ""), botAccountId, now = 777L)
        assertNotNull(fallback)
        assertEquals(777L, fallback.reply.at)
    }
}
