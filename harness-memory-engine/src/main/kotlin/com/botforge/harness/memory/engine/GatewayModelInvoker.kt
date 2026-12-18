package com.botforge.harness.memory.engine

import com.botforge.harness.core.ChatMessage
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest as HarnessModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.memory.ModelInvoker
import com.botforge.memory.ModelRequest as EngineModelRequest
import com.botforge.memory.ModelResponse
import kotlinx.coroutines.flow.collect

class GatewayModelInvoker(
    private val gateway: ModelGateway,
) : ModelInvoker {

    override suspend fun invoke(request: EngineModelRequest): ModelResponse {
        val messages = ArrayList<ChatMessage>(2)
        if (request.systemPrompt.isNotBlank()) messages += ChatMessage.system(request.systemPrompt)
        messages += ChatMessage.user(request.userPrompt)
        val harnessRequest = HarnessModelRequest(
            modelId = request.modelId,
            messages = messages,
            tools = emptyList(),
            temperature = request.temperature,
            stream = false,
        )
        val text = StringBuilder()
        gateway.complete(harnessRequest).collect { event ->
            if (event is ModelStreamEvent.TextDelta) text.append(event.text)
        }
        return ModelResponse(text = text.toString(), modelId = harnessRequest.modelId)
    }
}
