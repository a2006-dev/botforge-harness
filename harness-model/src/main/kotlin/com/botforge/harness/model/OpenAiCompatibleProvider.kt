package com.botforge.harness.model

import com.botforge.harness.core.ModelProvider
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonObject

open class OpenAiCompatibleProvider(
    override val id: String = "openai",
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
        val body = OpenAiWireFormat.encodeRequest(request, stream = request.stream)
        retryPolicy.run {
            if (request.stream) emitStream(body) else emitSingle(body)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<ModelStreamEvent>.emitStream(body: String) {
        val state = OpenAiStreamState()
        streamRequest(
            url = baseUrl.trimEnd('/') + "/chat/completions",
            headers = mergeHeaders(mapOf("Authorization" to "Bearer $apiKey")),
            body = body,
        ) { payload ->
            if (payload.data.trim() == "[DONE]") {
                state.sawDone = true
                false
            } else {
                processChunk(payload.data, state)
                true
            }
        }
        if (!state.sawDone) throw ModelProtocolException("openai stream ended without [DONE]")
        emitAll(state.assembler.completeAll().map { ModelStreamEvent.ToolCallComplete(it) })
        state.usage.toUsage()?.let { emit(it) }
        emit(ModelStreamEvent.Done)
    }

    private suspend fun FlowCollector<ModelStreamEvent>.emitSingle(body: String) {
        val raw = postJson(
            url = baseUrl.trimEnd('/') + "/chat/completions",
            headers = mergeHeaders(mapOf("Authorization" to "Bearer $apiKey")),
            body = body,
        )
        val root = decodeOrNull(raw) ?: throw ModelProtocolException("openai response is not a json object")
        val choice = root.objects("choices").firstOrNull()
            ?: throw ModelProtocolException("openai response has no choices")
        val message = choice.obj("message")
        val content = message?.string("content") ?: choice.string("text")
        if (!content.isNullOrEmpty()) emit(ModelStreamEvent.TextDelta(content))
        message?.objects("tool_calls")?.forEachIndexed { index, call ->
            val function = call.obj("function")
            val callId = call.string("id") ?: "call_$index"
            val name = function?.string("name") ?: ""
            val rawArgs = function?.string("arguments") ?: ""
            emit(ModelStreamEvent.ToolCallDelta(callId, name, rawArgs))
            emit(
                ModelStreamEvent.ToolCallComplete(
                    com.botforge.harness.core.ToolCall(callId, name, parseArgumentsLenient(rawArgs))
                )
            )
        }
        root.obj("usage")?.let { usage ->
            val input = usage.int("prompt_tokens")
            if (input != null) {
                emit(ModelStreamEvent.Usage(input, usage.int("completion_tokens") ?: 0))
            }
        }
        emit(ModelStreamEvent.Done)
    }

    private suspend fun FlowCollector<ModelStreamEvent>.processChunk(
        payload: String,
        state: OpenAiStreamState,
    ) {
        val chunk = decodeOrNull(payload) ?: throw ModelProtocolException("openai stream chunk is not a json object")
        chunk.obj("usage")?.let { state.usage.absorbOpenAi(it) }
        for (choice in chunk.objects("choices")) {
            val delta = choice.obj("delta") ?: continue
            delta.string("content")?.takeIf { it.isNotEmpty() }?.let { emit(ModelStreamEvent.TextDelta(it)) }
            for (toolCall in delta.objects("tool_calls")) {
                val index = toolCall.int("index") ?: 0
                val function = toolCall.obj("function")
                val nameFragment = function?.string("name")
                val argsFragment = function?.string("arguments")
                if (nameFragment == null && argsFragment == null) continue
                val slot = state.assembler.slot(index, toolCall.string("id"))
                if (nameFragment != null) slot.name += nameFragment
                if (argsFragment != null) slot.arguments.append(argsFragment)
                emit(
                    ModelStreamEvent.ToolCallDelta(
                        callId = slot.callId,
                        name = nameFragment ?: "",
                        argsDelta = argsFragment ?: "",
                    )
                )
            }
        }
    }
}

internal class OpenAiStreamState {
    val assembler = OpenAiAssembler()
    val usage = UsageAccumulator()
    @Volatile
    var sawDone: Boolean = false
}

internal class OpenAiAssembler {
    class Slot(val callId: String) {
        var name: String = ""
        val arguments: StringBuilder = StringBuilder()
    }

    private val slots = LinkedHashMap<Int, Slot>()

    fun slot(index: Int, newCallId: String?): Slot =
        slots.getOrPut(index) { Slot(newCallId ?: "call_$index") }

    fun completeAll(): List<com.botforge.harness.core.ToolCall> =
        slots.toSortedMap().values.map { slot ->
            com.botforge.harness.core.ToolCall(
                slot.callId,
                slot.name,
                parseArgumentsLenient(slot.arguments.toString()),
            )
        }
}

internal class ClaudeStreamState {
    val assembler = ClaudeAssembler()
    val usage = UsageAccumulator()
    @Volatile
    var sawStop: Boolean = false
}

internal class ClaudeAssembler {
    private class Block(
        val callId: String,
        val name: String,
        val arguments: StringBuilder = StringBuilder(),
    )

    private val tools = LinkedHashMap<Int, Block>()

    fun contentBlockStart(
        index: Int,
        contentBlock: JsonObject,
    ): ModelStreamEvent.ToolCallDelta? {
        if (contentBlock.string("type") != "tool_use") return null
        val name = contentBlock.string("name") ?: ""
        val block = Block(
            callId = contentBlock.string("id") ?: "call_$index",
            name = name,
        )
        tools[index] = block
        contentBlock.obj("input")?.let { input ->
            if (input.isNotEmpty()) block.arguments.append(input.toString())
        }
        return ModelStreamEvent.ToolCallDelta(block.callId, block.name, "")
    }

    fun inputJsonDelta(index: Int, partialJson: String): ModelStreamEvent.ToolCallDelta? {
        val block = tools[index] ?: return null
        block.arguments.append(partialJson)
        return ModelStreamEvent.ToolCallDelta(block.callId, block.name, partialJson)
    }

    fun completeAll(): List<com.botforge.harness.core.ToolCall> =
        tools.toSortedMap().values.map { block ->
            com.botforge.harness.core.ToolCall(
                block.callId,
                block.name,
                parseArgumentsLenient(block.arguments.toString()),
            )
        }
}

internal class UsageAccumulator {
    private var inputTokens: Int? = null
    private var outputTokens: Int? = null

    fun absorbOpenAi(usage: JsonObject) {
        usage.int("prompt_tokens")?.let { inputTokens = it }
        usage.int("completion_tokens")?.let { outputTokens = it }
    }

    fun absorbClaudeStart(usage: JsonObject) {
        usage.int("input_tokens")?.let { inputTokens = it }
        usage.int("output_tokens")?.let { outputTokens = it }
    }

    fun absorbClaudeDelta(usage: JsonObject) {
        usage.int("input_tokens")?.let { if (inputTokens == null) inputTokens = it }
        usage.int("output_tokens")?.let { outputTokens = it }
    }

    fun toUsage(): ModelStreamEvent.Usage? {
        val input = inputTokens ?: return null
        return ModelStreamEvent.Usage(input, outputTokens ?: 0)
    }
}
