package com.botforge.harness.model

import com.botforge.harness.core.ModelProvider
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.ToolCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonObject

open class ClaudeProvider(
    override val id: String = "claude",
    baseUrl: String,
    apiKey: String,
    modelIdMatcher: (String) -> Boolean = { it.startsWith("claude", ignoreCase = true) },
    anthropicVersion: String = DEFAULT_ANTHROPIC_VERSION,
    extraHeaders: Map<String, String> = emptyMap(),
    firstByteTimeoutMs: Long = 30_000L,
    maxRetries: Int = RetryPolicy.DEFAULT_MAX_RETRIES,
) : BaseProvider(baseUrl, apiKey, extraHeaders, firstByteTimeoutMs, maxRetries), ModelProvider {

    private val matcher = modelIdMatcher
    private val version = anthropicVersion

    override fun isCompatible(modelId: String): Boolean = matcher(modelId)

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val body = ClaudeWireFormat.encodeRequest(request, stream = request.stream)
        retryPolicy.run {
            if (request.stream) emitStream(body) else emitSingle(body)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<ModelStreamEvent>.emitStream(body: String) {
        val state = ClaudeStreamState()
        streamRequest(
            url = messagesUrl(),
            headers = mergeHeaders(authHeaders()),
            body = body,
        ) { payload ->
            processPayload(payload.data, payload.eventName, state)
        }
        if (!state.sawStop) throw ModelProtocolException("claude stream ended without message_stop")
        emitAll(state.assembler.completeAll().map { ModelStreamEvent.ToolCallComplete(it) })
        state.usage.toUsage()?.let { emit(it) }
        emit(ModelStreamEvent.Done)
    }

    private suspend fun FlowCollector<ModelStreamEvent>.emitSingle(body: String) {
        val raw = postJson(
            url = messagesUrl(),
            headers = mergeHeaders(authHeaders()),
            body = body,
        )
        val root = decodeOrNull(raw) ?: throw ModelProtocolException("claude response is not a json object")
        root.objects("content").forEachIndexed { index, block ->
            when (block.string("type")) {
                "text" -> block.string("text")?.takeIf { it.isNotEmpty() }?.let {
                    emit(ModelStreamEvent.TextDelta(it))
                }
                "tool_use" -> {
                    val callId = block.string("id") ?: "call_$index"
                    val name = block.string("name") ?: ""
                    val input = block.obj("input") ?: JsonObject(emptyMap())
                    emit(ModelStreamEvent.ToolCallDelta(callId, name, input.toString()))
                    emit(ModelStreamEvent.ToolCallComplete(ToolCall(callId, name, input)))
                }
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
        state: ClaudeStreamState,
    ): Boolean {
        val event = decodeOrNull(data) ?: throw ModelProtocolException("claude stream event is not a json object")
        val type = event.string("type") ?: eventName
        when (type) {
            "message_start" -> {
                event.obj("message")?.obj("usage")?.let { state.usage.absorbClaudeStart(it) }
            }
            "content_block_start" -> {
                val index = event.int("index") ?: 0
                event.obj("content_block")?.let { block ->
                    state.assembler.contentBlockStart(index, block)?.let { emit(it) }
                }
            }
            "content_block_delta" -> {
                val index = event.int("index") ?: 0
                val delta = event.obj("delta") ?: return true
                when (delta.string("type")) {
                    "text_delta" -> delta.string("text")?.takeIf { it.isNotEmpty() }?.let {
                        emit(ModelStreamEvent.TextDelta(it))
                    }
                    "input_json_delta" -> {
                        val partial = delta.string("partial_json") ?: ""
                        state.assembler.inputJsonDelta(index, partial)?.let { emit(it) }
                    }
                }
            }
            "content_block_stop" -> Unit
            "message_delta" -> {
                event.obj("usage")?.let { state.usage.absorbClaudeDelta(it) }
            }
            "message_stop" -> {
                state.sawStop = true
                return false
            }
            "error" -> {
                val message = event.obj("error")?.string("message") ?: data
                throw ModelProtocolException("claude stream error: $message")
            }
        }
        return true
    }

    private fun authHeaders(): Map<String, String> = mapOf(
        "x-api-key" to apiKey,
        "anthropic-version" to version,
    )

    private fun messagesUrl(): String {
        val root = baseUrl.trimEnd('/')
        return if (root.endsWith("/v1")) "$root/messages" else "$root/v1/messages"
    }

    companion object {
        const val DEFAULT_ANTHROPIC_VERSION: String = "2023-06-01"
    }
}
