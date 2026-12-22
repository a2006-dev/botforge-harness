package com.botforge.harness.adapters.qq

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.OutboundMessage
import com.botforge.harness.core.SessionKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class RecordingHttp : QqHttp {
    val requests = mutableListOf<QqHttpRequest>()
    var failWith: QqApiError? = null

    override fun exchange(request: QqHttpRequest): QqHttpResponse {
        requests.add(request)
        if (request.url.endsWith("/app/getAppAccessToken")) {
            return QqHttpResponse(200, "{\"access_token\":\"token-1\",\"expires_in\":7200}")
        }
        failWith?.let { throw it }
        return QqHttpResponse(200, "{\"id\":\"sent-1\"}")
    }

    fun bodies(pathSuffix: String): List<JsonObject> = requests
        .filter { it.url.contains(pathSuffix) }
        .map { HarnessJson.parseToJsonElement(it.body ?: "{}") as JsonObject }

    fun paths(): List<String> = requests.map { it.url }
}

private fun groupPayload(
    messageId: String = "msg-group-1",
    groupOpenid: String = "group-openid",
    content: String = "<@!10086> hello",
    nickname: String = "群昵称",
    role: String = "admin",
): String = """
    {
      "op": 0,
      "s": 1,
      "t": "GROUP_AT_MESSAGE_CREATE",
      "d": {
        "id": "$messageId",
        "content": "$content",
        "timestamp": "2026-12-22T02:00:00Z",
        "group_openid": "$groupOpenid",
        "author": {
          "id": "author-1",
          "member_openid": "member-openid",
          "username": "全局昵称",
          "member_nickname": "$nickname",
          "member_role": "$role",
          "bot": false
        }
      }
    }
""".trimIndent()

private fun privatePayload(
    messageId: String = "msg-c2c-1",
    userOpenid: String = "user-openid",
    content: String = "hi",
): String = """
    {
      "op": 0,
      "s": 2,
      "t": "C2C_MESSAGE_CREATE",
      "d": {
        "id": "$messageId",
        "content": "$content",
        "timestamp": "2026-12-22T02:00:00Z",
        "author": {
          "id": "author-2",
          "user_openid": "$userOpenid",
          "username": "私聊昵称"
        }
      }
    }
""".trimIndent()

private fun adapter(http: RecordingHttp): QqOfficialAdapter = QqOfficialAdapter(
    api = QqOpenApi(appId = "app-1", clientSecret = "secret-1", http = http),
    botAccountId = "bot-1",
)

class QqOfficialAdapterTest {

    @Test
    fun groupMessageReachesTheInboundFlow() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        val decoded = assertNotNull(QqEventDecoder.decodeRaw(groupPayload(), "bot-1"))
        adapter.dispatch(decoded)
        val message = adapter.incoming().first()
        assertEquals(ChatType.GROUP, message.session.chatType)
        assertEquals("group-openid", message.session.chatId)
        assertEquals("qq", message.session.platform)
        assertEquals("bot-1", message.session.botAccountId)
        assertEquals("member-openid", message.sender.userId)
        assertEquals("群昵称", message.sender.displayName)
        assertEquals("hello", message.text)
        assertEquals("msg-group-1", message.messageId)
        assertFalse(message.sender.isOwner)
    }

    @Test
    fun repeatedDispatchIsDroppedOnce() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        val decoded = assertNotNull(QqEventDecoder.decodeRaw(privatePayload(), "bot-1"))
        adapter.dispatch(decoded)
        adapter.dispatch(decoded)
        assertEquals("hi", adapter.incoming().first().text)
        assertNull(withTimeoutOrNull(200L) { adapter.incoming().first() })
    }

    @Test
    fun groupReplyUsesTheGroupEndpointWithIncreasingSeq() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        adapter.dispatch(assertNotNull(QqEventDecoder.decodeRaw(groupPayload(), "bot-1")))
        val session = SessionKey("qq", "bot-1", ChatType.GROUP, "group-openid")
        assertTrue(adapter.send(OutboundMessage(session, "first", replyToMessageId = "msg-group-1")))
        assertTrue(adapter.send(OutboundMessage(session, "second", replyToMessageId = "msg-group-1")))
        val bodies = http.bodies("/v2/groups/group-openid/messages")
        assertEquals(2, bodies.size)
        assertEquals("msg-group-1", bodies[0]["msg_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("1", bodies[0]["msg_seq"]?.jsonPrimitive?.contentOrNull)
        assertEquals("first", bodies[0]["content"]?.jsonPrimitive?.contentOrNull)
        assertEquals("2", bodies[1]["msg_seq"]?.jsonPrimitive?.contentOrNull)
        assertEquals("second", bodies[1]["content"]?.jsonPrimitive?.contentOrNull)
        assertEquals("0", bodies[0]["msg_type"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun privateReplyUsesTheUserEndpoint() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        adapter.dispatch(assertNotNull(QqEventDecoder.decodeRaw(privatePayload(), "bot-1")))
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "user-openid")
        assertTrue(adapter.send(OutboundMessage(session, "pong", replyToMessageId = "msg-c2c-1")))
        val bodies = http.bodies("/v2/users/user-openid/messages")
        assertEquals(1, bodies.size)
        assertEquals("msg-c2c-1", bodies[0]["msg_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("pong", bodies[0]["content"]?.jsonPrimitive?.contentOrNull)
        assertTrue(http.paths().none { it.contains("/v2/groups/") })
    }

    @Test
    fun sendWithoutKnownTargetIsRejected() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        val session = SessionKey("qq", "bot-1", ChatType.GROUP, "group-openid")
        assertFalse(adapter.send(OutboundMessage(session, "orphan", replyToMessageId = "unknown")))
        assertFalse(adapter.send(OutboundMessage(session, "orphan")))
        assertTrue(http.bodies("/messages").isEmpty())
    }

    @Test
    fun groupPassiveRepliesStopAfterFive() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        adapter.dispatch(assertNotNull(QqEventDecoder.decodeRaw(groupPayload(), "bot-1")))
        val session = SessionKey("qq", "bot-1", ChatType.GROUP, "group-openid")
        val results = (1..6).map { index ->
            adapter.send(OutboundMessage(session, "reply-$index", replyToMessageId = "msg-group-1"))
        }
        assertEquals(listOf(true, true, true, true, true, false), results)
        assertEquals(5, http.bodies("/v2/groups/group-openid/messages").size)
    }

    @Test
    fun privatePassiveRepliesStopAfterFour() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        adapter.dispatch(assertNotNull(QqEventDecoder.decodeRaw(privatePayload(), "bot-1")))
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "user-openid")
        val results = (1..5).map { index ->
            adapter.send(OutboundMessage(session, "reply-$index", replyToMessageId = "msg-c2c-1"))
        }
        assertEquals(listOf(true, true, true, true, false), results)
        assertEquals(4, http.bodies("/v2/users/user-openid/messages").size)
    }

    @Test
    fun apiFailureMarksTheTargetExhausted() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        adapter.dispatch(assertNotNull(QqEventDecoder.decodeRaw(groupPayload(), "bot-1")))
        val session = SessionKey("qq", "bot-1", ChatType.GROUP, "group-openid")
        http.failWith = QqApiError("rejected", 40034001)
        assertFalse(adapter.send(OutboundMessage(session, "first", replyToMessageId = "msg-group-1")))
        http.failWith = null
        assertFalse(adapter.send(OutboundMessage(session, "second", replyToMessageId = "msg-group-1")))
    }

    @Test
    fun proactiveSendRequiresARecentTarget() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        assertFalse(adapter.sendGroupText("group-openid", "nobody talking"))
        assertFalse(adapter.sendPrivateText("user-openid", "nobody talking"))
        adapter.dispatch(assertNotNull(QqEventDecoder.decodeRaw(groupPayload(), "bot-1")))
        assertTrue(adapter.sendGroupText("group-openid", "hello group"))
        assertEquals(1, http.bodies("/v2/groups/group-openid/messages").size)
    }

    @Test
    fun blankTextIsNotSent() = runBlocking {
        val http = RecordingHttp()
        val adapter = adapter(http)
        adapter.dispatch(assertNotNull(QqEventDecoder.decodeRaw(groupPayload(), "bot-1")))
        val session = SessionKey("qq", "bot-1", ChatType.GROUP, "group-openid")
        assertFalse(adapter.send(OutboundMessage(session, "   ", replyToMessageId = "msg-group-1")))
        assertTrue(http.bodies("/messages").isEmpty())
    }

    @Test
    fun platformIsQqAndOfflineUntilStarted() {
        val adapter = adapter(RecordingHttp())
        assertEquals("qq", adapter.platform)
        assertFalse(adapter.isAvailable())
    }
}
