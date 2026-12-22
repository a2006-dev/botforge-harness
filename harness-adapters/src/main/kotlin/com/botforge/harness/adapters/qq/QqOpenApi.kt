package com.botforge.harness.adapters.qq

import com.botforge.harness.core.HarnessJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class QqApiError(message: String, val code: Int? = null) : Exception(message)

class QqCredentialError(message: String) : Exception(message)

data class QqHttpRequest(
    val url: String,
    val method: String,
    val headers: Map<String, String>,
    val body: String?,
)

data class QqHttpResponse(
    val status: Int,
    val body: String,
    val traceId: String? = null,
)

interface QqHttp {
    fun exchange(request: QqHttpRequest): QqHttpResponse
}

class QqUrlHttp : QqHttp {
    override fun exchange(request: QqHttpRequest): QqHttpResponse {
        val connection = URL(request.url).openConnection() as HttpURLConnection
        connection.requestMethod = request.method
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.doOutput = request.body != null
        connection.doInput = true
        request.headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        if (request.body != null) {
            connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
        }
        val status = connection.responseCode
        val text = (if (status >= 400) connection.errorStream else connection.inputStream)
            ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        val traceId = connection.headerFields["x-tps-trace-id"]?.firstOrNull()
        return QqHttpResponse(status, text, traceId)
    }
}

data class QqSendResult(
    val messageId: String,
    val eventId: String?,
)

class QqOpenApi(
    private val appId: String,
    private val clientSecret: String,
    private val endpoint: String = "https://api.bot.qq.com",
    private val http: QqHttp = QqUrlHttp(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val lock = Any()
    private var token: String? = null
    private var tokenExpiresAt: Long = 0L

    val base: String
        get() = endpoint.trimEnd('/')

    fun invalidateToken() {
        synchronized(lock) {
            token = null
            tokenExpiresAt = 0L
        }
    }

    fun accessToken(): String {
        synchronized(lock) {
            val cached = token
            if (cached != null && clock() < tokenExpiresAt) return cached
        }
        val body = buildJsonObject {
            this.put("appId", JsonPrimitive(appId))
            this.put("clientSecret", JsonPrimitive(clientSecret))
        }
        val response = http.exchange(
            QqHttpRequest(
                url = base + "/app/getAppAccessToken",
                method = "POST",
                headers = mapOf("Content-Type" to "application/json"),
                body = HarnessJson.encode(body),
            ),
        )
        val data = parse(response.body)
        val expiresIn = data["expires_in"]?.jsonPrimitive?.intOrNull
        val value = data["access_token"]?.jsonPrimitive?.contentOrNull
        val code = data["code"]?.jsonPrimitive?.intOrNull
        if (value.isNullOrBlank() || expiresIn == null || expiresIn <= 0) {
            val message = data["message"]?.jsonPrimitive?.contentOrNull ?: response.body
            if (code != null && code in CREDENTIAL_ERRORS) throw QqCredentialError(message)
            throw QqApiError(message, code)
        }
        synchronized(lock) {
            token = value
            tokenExpiresAt = clock() + maxOf((expiresIn - REFRESH_MARGIN_SECONDS) * 1000L, 5_000L)
        }
        return value
    }

    private fun parse(text: String): JsonObject {
        val element = runCatching { HarnessJson.parseToJsonElement(text) }.getOrNull()
        return element as? JsonObject ?: JsonObject(mapOf("message" to JsonPrimitive(text)))
    }

    private fun errCode(data: JsonObject): Int? =
        data["err_code"]?.jsonPrimitive?.intOrNull ?: data["code"]?.jsonPrimitive?.intOrNull

    fun request(
        method: String,
        path: String,
        body: JsonElement? = null,
        params: Map<String, String> = emptyMap(),
    ): JsonObject {
        val query = params.entries
            .filter { it.value.isNotBlank() }
            .joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
        val target = if (query.isEmpty()) base + path else "$base$path?$query"
        for (attempt in 0..MAX_ATTEMPTS) {
            val bearer = accessToken()
            val headers = mutableMapOf("Authorization" to "QQBot $bearer", "X-Union-Appid" to appId)
            if (body != null) headers["Content-Type"] = "application/json"
            val response = http.exchange(
                QqHttpRequest(target, method, headers, body?.let { HarnessJson.encode(it) }),
            )
            if (response.status == 401 && attempt == 0) {
                invalidateToken()
                continue
            }
            val data = parse(response.body)
            val code = errCode(data)
            if (code != null) {
                if (attempt == 0 && isRetryable(code)) {
                    invalidateToken()
                    continue
                }
                throw QqApiError(data["message"]?.jsonPrimitive?.contentOrNull ?: response.body, code)
            }
            if (response.status < 200 || response.status >= 300) {
                throw QqApiError("HTTP ${response.status}: ${response.body}", null)
            }
            return data
        }
        throw QqApiError("request failed after retries: $target", null)
    }

    fun sendText(
        channelId: String,
        text: String,
        scope: QqReplyScope,
        claim: QqReplyClaim?,
    ): QqSendResult {
        val body = buildJsonObject {
            this.put("msg_type", JsonPrimitive(0))
            this.put("content", JsonPrimitive(text))
            claim?.messageId?.let { id -> this.put("msg_id", JsonPrimitive(id)) }
            claim?.eventId?.let { id -> this.put("event_id", JsonPrimitive(id)) }
            claim?.let { owned -> this.put("msg_seq", JsonPrimitive(owned.msgSeq)) }
        }
        val path = if (scope == QqReplyScope.GROUP) {
            "/v2/groups/${encode(channelId)}/messages"
        } else {
            "/v2/users/${encode(channelId)}/messages"
        }
        val data = request("POST", path, body)
        return QqSendResult(
            messageId = data["message_id"]?.jsonPrimitive?.contentOrNull ?: "",
            eventId = data["event_id"]?.jsonPrimitive?.contentOrNull,
        )
    }

    fun groupInfo(groupOpenid: String): JsonObject =
        request("GET", "/v2/groups/${encode(groupOpenid)}/info")

    fun groupBotState(groupOpenid: String): JsonObject =
        request("GET", "/v2/groups/${encode(groupOpenid)}/bot_state")

    fun groupMembers(groupOpenid: String, cursor: String): JsonObject =
        request("GET", "/v2/groups/${encode(groupOpenid)}/members", params = mapOf("cursor" to cursor))

    fun groupMember(groupOpenid: String, memberOpenid: String): JsonObject =
        request("GET", "/v2/groups/${encode(groupOpenid)}/members/${encode(memberOpenid)}")

    fun removeGroupMembers(groupOpenid: String, memberOpenids: List<String>): JsonObject =
        request(
            "POST",
            "/v2/groups/${encode(groupOpenid)}/batch_remove_members",
            buildJsonObject {
                this.put("member_openids", buildJsonArray { memberOpenids.forEach { element -> this.add(JsonPrimitive(element)) } })
            },
        )

    fun groupBlacklist(groupOpenid: String, cursor: String, limit: Int): JsonObject =
        request(
            "GET",
            "/v2/groups/${encode(groupOpenid)}/member_blacklist",
            params = mapOf("cursor" to cursor, "limit" to limit.toString()),
        )

    fun updateGroupBlacklist(groupOpenid: String, op: String, memberOpenids: List<String>): JsonObject =
        request(
            "POST",
            "/v2/groups/${encode(groupOpenid)}/member_blacklist",
            buildJsonObject {
                this.put("op", JsonPrimitive(op))
                this.put("member_openids", buildJsonArray { memberOpenids.forEach { element -> this.add(JsonPrimitive(element)) } })
            },
        )

    fun groupJoinRequests(groupOpenid: String, cursor: String, limit: Int): JsonObject =
        request(
            "GET",
            "/v2/groups/${encode(groupOpenid)}/join_request_list",
            params = mapOf("cursor" to cursor, "limit" to limit.toString()),
        )

    fun approveJoinRequest(
        groupOpenid: String,
        memberOpenid: String,
        op: String,
        joinRequestId: String,
        rejectReason: String?,
        addToMemberBlacklist: Boolean,
    ): JsonObject = request(
        "POST",
        "/v2/groups/${encode(groupOpenid)}/approval_join_request/${encode(memberOpenid)}",
        buildJsonObject {
            this.put("op", JsonPrimitive(op))
            this.put("join_request_id", JsonPrimitive(joinRequestId))
            rejectReason?.let { reason -> this.put("reject_reason", JsonPrimitive(reason)) }
            if (addToMemberBlacklist) this.put("add_to_member_blacklist", JsonPrimitive(true))
        },
    )

    fun muteMembers(groupOpenid: String, memberOpenids: List<String>, muteUntil: String): JsonObject =
        request(
            "POST",
            "/v2/groups/${encode(groupOpenid)}/restrict_chat_setting",
            buildJsonObject {
                this.put("members", buildJsonArray {
                    memberOpenids.forEach { member ->
                        this.add(buildJsonObject {
                            this.put("member_openid", JsonPrimitive(member))
                            this.put("mute_until", JsonPrimitive(muteUntil))
                        })
                    }
                })
            },
        )

    fun unmuteMembers(groupOpenid: String, memberOpenids: List<String>): JsonObject =
        request(
            "POST",
            "/v2/groups/${encode(groupOpenid)}/restrict_chat_setting",
            buildJsonObject {
                this.put("members", buildJsonArray {
                    memberOpenids.forEach { member ->
                        this.add(buildJsonObject { this.put("member_openid", JsonPrimitive(member)) })
                    }
                })
            },
        )

    fun groupAnnouncements(groupOpenid: String, cursor: String, limit: Int): JsonObject =
        request(
            "GET",
            "/v2/groups/${encode(groupOpenid)}/announcements",
            params = mapOf("cursor" to cursor, "limit" to limit.toString()),
        )

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun isRetryable(code: Int): Boolean =
        code in RETRYABLE_RANGE || code == RETRYABLE_MESSAGE_REJECTED

    private companion object {
        const val REFRESH_MARGIN_SECONDS = 60
        const val MAX_ATTEMPTS = 1
        val RETRYABLE_RANGE = 50000000..59999999
        const val RETRYABLE_MESSAGE_REJECTED = 40011027
        val CREDENTIAL_ERRORS = setOf(10004, 100007, 100016)
    }
}
