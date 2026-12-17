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

internal object OpenAiResponsesWireFormat {

    fun encodeRequest(request: ModelRequest): String = buildJsonObject {
        put("model", request.modelId)
        put("input", buildJsonArray {
            request.messages.forEach { add(encodeMessage(it)) }
        })
        put("stream", request.stream)
        if (request.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                request.tools.forEach { add(encodeTool(it)) }
            })
        }
        request.temperature?.let { put("temperature", it) }
        request.maxOutputTokens?.let { put("max_output_tokens", it) }
    }.toString()

    private fun encodeMessage(message: ChatMessage): JsonObject = buildJsonObject {
        put("role", roleName(message.role))
        val partType = if (message.role == MessageRole.ASSISTANT) "output_text" else "input_text"
        put("content", buildJsonArray {
            add(buildJsonObject {
                put("type", partType)
                put("text", message.content)
            })
        })
    }

    private fun roleName(role: MessageRole): String = when (role) {
        MessageRole.SYSTEM -> "system"
        MessageRole.ASSISTANT -> "assistant"
        MessageRole.USER -> "user"
        MessageRole.TOOL -> "user"
    }

    private fun encodeTool(spec: ToolSpec): JsonObject = buildJsonObject {
        put("type", "function")
        put("name", spec.name)
        put("description", spec.description)
        put("parameters", spec.parameters.toJson())
    }
}

open class OpenAIResponsesProvider(
    override val id: String = "openai-responses",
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
        val body = OpenAiResponsesWireFormat.encodeRequest(request)
        retryPolicy.run {
            if (request.stream) emitStream(body) else emitSingle(body)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<ModelStreamEvent>.emitStream(body: String) {
        streamRequest(
            url = responsesUrl(),
            headers = mergeHeaders(authHeaders()),
            body = body,
        ) { payload ->
            processPayload(payload.data, payload.eventName)
        }
    }

    private suspend fun FlowCollector<ModelStreamEvent>.emitSingle(body: String) {
        val raw = postJson(
            url = responsesUrl(),
            headers = mergeHeaders(authHeaders()),
            body = body,
        )
        val root = decodeOrNull(raw) ?: throw ModelProtocolException("openai responses body is not a json object")
        for (item in root.objects("output")) {
            when (item.string("type")) {
                "message" -> {
                    for (part in item.objects("content")) {
                        part.string("text")?.takeIf { it.isNotEmpty() }?.let {
                            emit(ModelStreamEvent.TextDelta(it))
                        }
                    }
                }
                "function_call" -> emit(ModelStreamEvent.ToolCallComplete(toToolCall(item)))
            }
        }
        root.obj("usage")?.let { usage ->
            val input = usage.int("input_tokens")
            if (input != null) emit(ModelStreamEvent.Usage(input, usage.int("output_tokens") ?: 0))
        }
        emit(ModelStreamEvent.Done)
    }

    private suspend fun FlowCollector<ModelStreamEvent>.processPayload(
        data: String,
        eventName: String,
    ): Boolean {
        val event = decodeOrNull(data) ?: throw ModelProtocolException("openai responses event is not a json object")
        val type = eventName.ifEmpty { event.string("type") ?: "" }
        when (type) {
            "response.output_text.delta" -> {
                event.string("delta")?.takeIf { it.isNotEmpty() }?.let {
                    emit(ModelStreamEvent.TextDelta(it))
                }
            }
            "response.output_item.done" -> {
                val item = event.obj("item")
                if (item?.string("type") == "function_call") {
                    emit(ModelStreamEvent.ToolCallComplete(toToolCall(item)))
                }
            }
            "response.completed" -> {
                event.obj("response")?.obj("usage")?.let { usage ->
                    val input = usage.int("input_tokens")
                    if (input != null) emit(ModelStreamEvent.Usage(input, usage.int("output_tokens") ?: 0))
                }
                emit(ModelStreamEvent.Done)
                return false
            }
            "response.failed" -> {
                val message = event.obj("response")?.obj("error")?.string("message")
                    ?: event.string("message")
                    ?: data
                throw ModelProtocolException("openai responses stream failed: $message")
            }
            "error" -> {
                val message = event.obj("error")?.string("message") ?: event.string("message") ?: data
                throw ModelProtocolException("openai responses stream error: $message")
            }
        }
        return true
    }

    private fun toToolCall(item: JsonObject): ToolCall = ToolCall(
        callId = item.string("call_id") ?: item.string("id") ?: "",
        name = item.string("name") ?: "",
        arguments = parseArgumentsLenient(item.string("arguments") ?: ""),
    )

    private fun authHeaders(): Map<String, String> = mapOf("Authorization" to "Bearer $apiKey")

    private fun responsesUrl(): String = baseUrl.trimEnd('/') + "/responses"
}
