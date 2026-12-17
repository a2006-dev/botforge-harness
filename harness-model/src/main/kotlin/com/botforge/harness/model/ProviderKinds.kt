package com.botforge.harness.model

import com.botforge.harness.core.ModelProvider

enum class ProviderKind {
    LOCAL_GATEWAY,
    LOCAL_MODEL,
    OPENAI,
    OPENAI_RESPONSES,
    OPENCODE,
    CLAUDE,
    GEMINI,
    OLLAMA,
    QWEN,
    KIMI,
    MIMO,
    DEEPSEEK,
    MISTRAL,
    OPENROUTER,
    FOUR_ROUTER,
    NOUS_PORTAL,
    DOUBAO,
    NVIDIA,
    TOOLPKG_JS,
}

data class ResolvedModelConfig(
    val providerType: ProviderKind,
    val apiEndpoint: String,
    val apiKey: String,
    val modelName: String,
    val customHeaders: Map<String, String> = emptyMap(),
    val supportsVision: Boolean = false,
    val supportsAudio: Boolean = false,
    val supportsVideo: Boolean = false,
    val enableToolCall: Boolean = true,
    val builtinTools: List<String> = emptyList(),
    val firstByteTimeoutMs: Long = 30_000L,
    val maxRetries: Int = RetryPolicy.DEFAULT_MAX_RETRIES,
)

interface ModelProviderFactory {
    fun create(config: ResolvedModelConfig): ModelProvider
}

object DefaultModelProviderFactory : ModelProviderFactory {

    override fun create(config: ResolvedModelConfig): ModelProvider = when (config.providerType) {
        ProviderKind.CLAUDE -> ClaudeProvider(
            id = config.providerType.name.lowercase(),
            baseUrl = config.apiEndpoint,
            apiKey = config.apiKey,
            modelIdMatcher = { true },
            extraHeaders = config.customHeaders,
            firstByteTimeoutMs = config.firstByteTimeoutMs,
            maxRetries = config.maxRetries,
        )

        ProviderKind.GEMINI -> GeminiProvider(
            id = config.providerType.name.lowercase(),
            baseUrl = config.apiEndpoint,
            apiKey = config.apiKey,
            modelIdMatcher = { true },
            extraHeaders = config.customHeaders,
            firstByteTimeoutMs = config.firstByteTimeoutMs,
            maxRetries = config.maxRetries,
        )

        ProviderKind.OPENAI_RESPONSES -> OpenAIResponsesProvider(
            id = config.providerType.name.lowercase(),
            baseUrl = config.apiEndpoint,
            apiKey = config.apiKey,
            modelIdMatcher = { true },
            extraHeaders = config.customHeaders,
            firstByteTimeoutMs = config.firstByteTimeoutMs,
            maxRetries = config.maxRetries,
        )

        ProviderKind.OPENAI,
        ProviderKind.OPENCODE,
        ProviderKind.OLLAMA,
        ProviderKind.QWEN,
        ProviderKind.KIMI,
        ProviderKind.MIMO,
        ProviderKind.DEEPSEEK,
        ProviderKind.MISTRAL,
        ProviderKind.OPENROUTER,
        ProviderKind.FOUR_ROUTER,
        ProviderKind.NOUS_PORTAL,
        ProviderKind.DOUBAO,
        ProviderKind.NVIDIA,
        ProviderKind.LOCAL_GATEWAY,
        -> OpenAiCompatibleProvider(
            id = config.providerType.name.lowercase(),
            baseUrl = config.apiEndpoint,
            apiKey = config.apiKey,
            modelIdMatcher = { true },
            extraHeaders = config.customHeaders,
            firstByteTimeoutMs = config.firstByteTimeoutMs,
            maxRetries = config.maxRetries,
        )

        ProviderKind.LOCAL_MODEL,
        ProviderKind.TOOLPKG_JS -> throw UnsupportedOperationException(
            "provider kind " + config.providerType + " is not implemented yet"
        )
    }
}
