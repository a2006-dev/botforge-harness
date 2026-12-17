package com.botforge.harness.model

import com.botforge.harness.core.ChatMessage
import com.botforge.harness.core.MessageRole
import com.botforge.harness.core.ModelProvider
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal object GeminiWireFormat {

    fun encodeRequest(request: ModelRequest): String = buildJsonObject {
        put("contents", buildJsonArray {
            request.messages.filter { it.role != MessageRole.SYSTEM }.forEach { add(encodeMessage(it)) }
        })
        val systemParts = request.messages.filter { it.role == MessageRole.SYSTEM }.map { it.content }
        if (systemParts.isNotEmpty()) {
            putJsonObject("systemInstruction") {
                put("parts", buildJsonArray {
                    systemParts.forEach { text ->
                        add(buildJsonObject { put("text", text) })
                    }
                })
            }
        }
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("functionDeclarations", buildJsonArray {
                        request.tools.forEach { add(encodeTool(it)) }
                    })
                })
            })
        }
        if (request.temperature != null || request.maxOutputTokens != null) {
            putJsonObject("generationConfig") {
                request.temperature?.let { put("temperature", it) }
                request.maxOutputTokens?.let { put("maxOutputTokens", it) }
            }
        }
    }.toString()

    private fun encodeMessage(message: ChatMessage): JsonObject = buildJsonObject {
        put("role", if (message.role == MessageRole.ASSISTANT) "model" else "user")
        put("parts", buildJsonArray {
            add(buildJsonObject { put("text", message.content) })
        })
    }

    private fun encodeTool(spec: ToolSpec): JsonObject = buildJsonObject {
        put("name", spec.name)
        put("description", spec.description)
        put("parameters", spec.parameters.toJson())
    }
}

internal class GeminiStreamState {
    private var calls: Int = 0

    fun nextCallId(): Int {
        calls += 1
        return calls
    }
}

open class GeminiProvider(
    override val id: String = "gemini",
    baseUrl: String,
    apiKey: String,
    modelIdMatcher: (String) -> Boolean = { true },
    extraHeaders: Map<String, String> = emptyMap(),
    firstByteTimeoutMs: Long = 30_000L,
    maxRetries: Int = RetryPolicy.DEFAULT_MAX_RETRIES,
) : BaseProvider(baseUrl, apiKey, extraHeaders, firstByteTimeoutMs, maxRetries), ModelProvider {

    private val matcher = modelIdMatcher

    override fun isCompatible(modelId: String): Boolean = matcher(modelId)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val body = GeminiWireFormat.encodeRequest(request)
        retryPolicy.run {
            if (request.stream) emitStream(request, body) else emitSingle(request, body)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<ModelStreamEvent>.emitStream(request: ModelRequest, body: String) {
        val state = GeminiStreamState()
        streamRequest(
            url = generateUrl(request, stream = true),
            headers = mergeHeaders(authHeaders()),
            body = body,
        ) { payload ->
            val chunk = decodeOrNull(payload.data)
                ?: throw ModelProtocolException("gemini stream chunk is not a json object")
            absorb(chunk, state)
            true
        }
        emit(ModelStreamEvent.Done)
    }

    private suspend fun FlowCollector<ModelStreamEvent>.emitSingle(request: ModelRequest, body: String) {
        val raw = postJson(
            url = generateUrl(request, stream = false),
            headers = mergeHeaders(authHeaders()),
            body = body,
        )
        val root = decodeOrNull(raw) ?: throw ModelProtocolException("gemini response is not a json object")
        absorb(root, GeminiStreamState())
        emit(ModelStreamEvent.Done)
    }

    private suspend fun FlowCollector<ModelStreamEvent>.absorb(root: JsonObject, state: GeminiStreamState) {
        root.obj("usageMetadata")?.let { usage ->
            val input = usage.int("promptTokenCount")
            if (input != null) emit(ModelStreamEvent.Usage(input, usage.int("candidatesTokenCount") ?: 0))
        }
        val candidate = root.objects("candidates").firstOrNull() ?: return
        val content = candidate.obj("content") ?: return
        for (part in content.objects("parts")) {
            part.string("text")?.takeIf { it.isNotEmpty() }?.let {
                emit(ModelStreamEvent.TextDelta(it))
            }
            part.obj("functionCall")?.let { call ->
                val name = call.string("name") ?: ""
                val callId = "gemini-" + state.nextCallId()
                emit(
                    ModelStreamEvent.ToolCallComplete(
                        ToolCall(callId, name, call.obj("args") ?: JsonObject(emptyMap()))
                    )
                )
            }
        }
    }

    private fun authHeaders(): Map<String, String> = mapOf("x-goog-api-key" to apiKey)

    private fun generateUrl(request: ModelRequest, stream: Boolean): String {
        val root = baseUrl.trimEnd('/')
        val method = if (stream) ":streamGenerateContent?alt=sse" else ":generateContent"
        return "${root}/models/${request.modelId}${method}"
    }
}
