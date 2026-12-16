package com.botforge.harness.model

import com.botforge.harness.core.ChatMessage
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.ModelProvider
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class ModelGatewayTest {

    private class FakeProvider(
        override val id: String,
        private val matches: (String) -> Boolean,
        private val events: List<ModelStreamEvent>,
    ) : ModelProvider {
        override fun isCompatible(modelId: String): Boolean = matches(modelId)
        override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flowOf(*events.toTypedArray())
    }

    @Test
    fun selectsFirstCompatibleProvider() = runBlocking {
        val first = FakeProvider("first", { it == "model-a" }, listOf(ModelStreamEvent.TextDelta("a")))
        val second = FakeProvider("second", { it == "model-b" }, listOf(ModelStreamEvent.TextDelta("b"), ModelStreamEvent.Done))
        val gateway = DefaultModelGateway(listOf(first, second))
        assertEquals(listOf("first", "second"), gateway.providers().map { it.id })
        val request = ModelRequest(modelId = "model-b", messages = emptyList(), tools = emptyList())
        assertEquals(
            listOf(ModelStreamEvent.TextDelta("b"), ModelStreamEvent.Done),
            gateway.complete(request).toList(),
        )
    }

    @Test
    fun throwsForUnmatchedModel() = runBlocking {
        val gateway = DefaultModelGateway(listOf(FakeProvider("only", { it == "model-a" }, emptyList())))
        val request = ModelRequest(modelId = "model-z", messages = emptyList(), tools = emptyList())
        val error = assertFailsWith<NoProviderForModelException> {
            gateway.complete(request).toList()
        }
        assertEquals("model-z", error.modelId)
    }
}

class WireFormatsTest {

    @Test
    fun openAiEncodesStreamingRequest() {
        val request = ModelRequest(
            modelId = "gpt-x",
            messages = listOf(ChatMessage.user("hi")),
            tools = emptyList(),
            temperature = 0.5,
            maxOutputTokens = 64,
        )
        assertEquals(
            "{\"model\":\"gpt-x\",\"stream\":true,\"stream_options\":{\"include_usage\":true},\"temperature\":0.5,\"max_tokens\":64,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
            OpenAiWireFormat.encodeRequest(request, stream = true),
        )
    }

    @Test
    fun openAiEncodesToolResultMessage() {
        val request = ModelRequest(
            modelId = "gpt-x",
            messages = listOf(ChatMessage.tool("call-1", "42")),
            tools = emptyList(),
            stream = false,
        )
        assertEquals(
            "{\"model\":\"gpt-x\",\"stream\":false,\"messages\":[{\"role\":\"tool\",\"content\":\"42\",\"tool_call_id\":\"call-1\"}]}",
            OpenAiWireFormat.encodeRequest(request, stream = false),
        )
    }

    @Test
    fun claudeMergesSystemMessagesAndDefaultsMaxTokens() {
        val request = ModelRequest(
            modelId = "claude-x",
            messages = listOf(ChatMessage.system("s1"), ChatMessage.user("hi"), ChatMessage.system("s2")),
            tools = emptyList(),
        )
        assertEquals(
            "{\"model\":\"claude-x\",\"max_tokens\":4096,\"stream\":true,\"system\":\"s1\\n\\ns2\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"hi\"}]}]}",
            ClaudeWireFormat.encodeRequest(request, stream = true),
        )
        assertEquals(4096, ClaudeWireFormat.DEFAULT_MAX_TOKENS)
    }

    @Test
    fun claudeEncodesToolResultMessage() {
        val request = ModelRequest(
            modelId = "claude-x",
            messages = listOf(ChatMessage.tool("call-1", "42")),
            tools = emptyList(),
            maxOutputTokens = 128,
            stream = false,
        )
        assertEquals(
            "{\"model\":\"claude-x\",\"max_tokens\":128,\"stream\":false,\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"call-1\",\"content\":\"42\"}]}]}",
            ClaudeWireFormat.encodeRequest(request, stream = false),
        )
    }
}

class ProviderSupportTest {

    @Test
    fun readsTypedFieldsFromJsonObject() {
        val json = HarnessJson.parseToJsonElement(
            "{\"s\":\"text\",\"n\":42,\"ns\":\"7\",\"obj\":{\"k\":true},\"arr\":[{\"a\":1},2,{\"b\":2}]}",
        ) as JsonObject
        assertEquals("text", json.string("s"))
        assertNull(json.string("n"))
        assertEquals(42, json.int("n"))
        assertEquals(7, json.int("ns"))
        assertNull(json.int("s"))
        assertEquals(JsonObject(mapOf("k" to JsonPrimitive(true))), json.obj("obj"))
        assertNull(json.obj("arr"))
        assertEquals(2, json.objects("arr").size)
        assertEquals(1, json.objects("arr").first().int("a"))
        assertTrue(json.objects("s").isEmpty())
    }

    @Test
    fun parseArgumentsLenientFallsBackToRaw() {
        assertEquals(JsonObject(emptyMap()), parseArgumentsLenient("   "))
        assertEquals(JsonObject(mapOf("a" to JsonPrimitive(1))), parseArgumentsLenient("{\"a\":1}"))
        assertEquals(JsonObject(mapOf("raw" to JsonPrimitive("not json"))), parseArgumentsLenient("not json"))
        assertEquals(JsonObject(mapOf("raw" to JsonPrimitive("[1]"))), parseArgumentsLenient("[1]"))
    }
}
