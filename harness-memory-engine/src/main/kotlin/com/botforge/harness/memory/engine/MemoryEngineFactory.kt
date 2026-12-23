package com.botforge.harness.memory.engine

import com.botforge.harness.core.ModelGateway
import com.botforge.memory.EngineConfig
import com.botforge.memory.EmbeddingProvider
import com.botforge.memory.MemoryDao
import com.botforge.memory.MemoryEngine
import com.botforge.memory.MemoryEngines
import com.botforge.memory.ModelInvoker
import com.botforge.memory.TokenizerRegistry

object MemoryEngineFactory {

    fun createPort(
        dao: MemoryDao,
        modelId: String = MemoryEnginePortBridge.DEFAULT_MODEL_ID,
        modelContextWindow: Int = MemoryEnginePortBridge.DEFAULT_CONTEXT_WINDOW,
        gateway: ModelGateway? = null,
        allowGlobalMemoryWrite: Boolean = false,
        embeddingProvider: EmbeddingProvider? = null,
    ): MemoryEnginePortBridge {
        val invoker: GatewayModelInvoker? = gateway?.let { GatewayModelInvoker(it, modelId) }
        TokenizerRegistry.registerForModel(modelId, TokenizerRegistry.get(TokenizerRegistry.BPE))
        val engine: MemoryEngine = MemoryEngines.create(
            dao = dao,
            config = EngineConfig(
                modelContextWindow = modelContextWindow,
                modelId = modelId,
                tokenizer = TokenizerRegistry.BPE,
            ),
            invoker = invoker,
            allowGlobalMemoryWrite = allowGlobalMemoryWrite,
            embeddingProvider = embeddingProvider,
        )
        return MemoryEnginePortBridge(
            engine = engine,
            defaultModelId = modelId,
            defaultContextWindow = modelContextWindow,
            fallbackTruncation = gateway == null,
            modelInvoker = invoker,
        )
    }
}
