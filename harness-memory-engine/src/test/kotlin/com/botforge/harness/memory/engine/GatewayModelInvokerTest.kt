package com.botforge.harness.memory.engine

import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.MessageRole
import com.botforge.memory.ModelRequest as EngineModelRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class GatewayModelInvokerTest {

    @Test
    fun invokeUsesConfiguredModelIdAndCollectsText() = runBlocking<Unit> {
        val captured = mutableListOf<ModelRequest>()
        val gateway = object : ModelGateway {
            override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
                captured += request
                emit(ModelStreamEvent.TextDelta("CONFIRM"))
                emit(ModelStreamEvent.Done)
            }
        }
        val invoker = GatewayModelInvoker(gateway, "model-x")
        val response = invoker.invoke(
            EngineModelRequest(
                modelId = "conflict-resolver",
                systemPrompt = "s",
                userPrompt = "u",
            ),
        )
        val sent = captured.single()
        assertEquals("model-x", sent.modelId)
        assertEquals(GatewayModelInvoker.DEFAULT_MAX_OUTPUT_TOKENS, sent.maxOutputTokens)
        assertFalse(sent.stream)
        assertEquals(listOf(MessageRole.SYSTEM, MessageRole.USER), sent.messages.map { it.role })
        assertEquals("s", sent.messages[0].content)
        assertEquals("u", sent.messages[1].content)
        assertEquals("CONFIRM", response.text)
        assertEquals("model-x", response.modelId)
        assertEquals(0, invoker.failureCount)
    }

    @Test
    fun invokeRecordsFailureCountAndLastMessage() = runBlocking<Unit> {
        val gateway = object : ModelGateway {
            override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
                throw IllegalStateException("boom")
            }
        }
        val invoker = GatewayModelInvoker(gateway, "model-x")
        assertFailsWith<IllegalStateException> {
            invoker.invoke(EngineModelRequest(modelId = "summary", systemPrompt = "s", userPrompt = "u"))
        }
        assertEquals(1, invoker.failureCount)
        assertEquals("boom", invoker.lastFailureMessage)
    }
}
