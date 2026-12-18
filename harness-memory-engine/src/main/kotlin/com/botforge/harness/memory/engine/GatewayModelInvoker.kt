package com.botforge.harness.memory.engine

import com.botforge.harness.core.ChatMessage
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest as HarnessModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.memory.ModelInvoker
import com.botforge.memory.ModelRequest as EngineModelRequest
import com.botforge.memory.ModelResponse
import kotlinx.coroutines.flow.collect
import java.util.concurrent.atomic.AtomicInteger

class GatewayModelInvoker(
    private val gateway: ModelGateway,
    private val modelId: String = MemoryEnginePortBridge.DEFAULT_MODEL_ID,
    private val maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
) : ModelInvoker {

    private val failureCounter = AtomicInteger(0)

    @Volatile
    private var lastFailure: Throwable? = null

    val failureCount: Int get() = failureCounter.get()

    val lastFailureMessage: String? get() = lastFailure?.message

    override suspend fun invoke(request: EngineModelRequest): ModelResponse {
        val messages = ArrayList<ChatMessage>(2)
        if (request.systemPrompt.isNotBlank()) messages += ChatMessage.system(request.systemPrompt)
        messages += ChatMessage.user(request.userPrompt)
        val harnessRequest = HarnessModelRequest(
            modelId = modelId,
            messages = messages,
            tools = emptyList(),
            temperature = request.temperature,
            maxOutputTokens = maxOutputTokens,
            stream = false,
        )
        val text = StringBuilder()
        try {
            gateway.complete(harnessRequest).collect { event ->
                if (event is ModelStreamEvent.TextDelta) text.append(event.text)
            }
        } catch (error: Throwable) {
            failureCounter.incrementAndGet()
            lastFailure = error
            throw error
        }
        return ModelResponse(text = text.toString(), modelId = modelId)
    }

    companion object {
        const val DEFAULT_MAX_OUTPUT_TOKENS: Int = 1024
    }
}
