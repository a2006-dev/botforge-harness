package com.botforge.harness.model

import com.botforge.harness.core.ModelProvider
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.IOException

class NoProviderForModelException(val modelId: String) :
    IOException("no provider is compatible with modelId=$modelId")

class ModelHttpException(
    val status: Int,
    val responseBody: String,
    providerId: String = "",
) : IOException("provider=$providerId http=$status body=${responseBody.take(512)}") {
    val retryable: Boolean get() = status in 500..599
}

class DefaultModelGateway(
    providers: List<ModelProvider>,
) : ModelGateway {

    private val providers: List<ModelProvider> = providers.toList()

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val provider = providers.firstOrNull { it.isCompatible(request.modelId) }
            ?: throw NoProviderForModelException(request.modelId)
        provider.complete(request).collect { emit(it) }
    }

    fun providers(): List<ModelProvider> = providers
}
