package com.botforge.harness.model

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProviderFactoryTest {

    private fun providerFactoryTestConfig(kind: ProviderKind): ResolvedModelConfig = ResolvedModelConfig(
        providerType = kind,
        apiEndpoint = "https://example.test/v1",
        apiKey = "test-key",
        modelName = "test-model",
    )

    @Test
    fun createsOpenAiCompatibleProvider() {
        val provider = DefaultModelProviderFactory.create(providerFactoryTestConfig(ProviderKind.OPENAI))
        assertTrue(provider is OpenAiCompatibleProvider)
        assertTrue(provider.isCompatible("whatever"))
    }

    @Test
    fun createsClaudeProvider() {
        val provider = DefaultModelProviderFactory.create(providerFactoryTestConfig(ProviderKind.CLAUDE))
        assertTrue(provider is ClaudeProvider)
        assertTrue(provider.isCompatible("whatever"))
    }

    @Test
    fun createsGeminiProvider() {
        val provider = DefaultModelProviderFactory.create(providerFactoryTestConfig(ProviderKind.GEMINI))
        assertTrue(provider is GeminiProvider)
        assertTrue(provider.isCompatible("whatever"))
    }

    @Test
    fun createsOpenAiResponsesProvider() {
        val provider = DefaultModelProviderFactory.create(providerFactoryTestConfig(ProviderKind.OPENAI_RESPONSES))
        assertTrue(provider is OpenAIResponsesProvider)
        assertTrue(provider.isCompatible("whatever"))
    }

    @Test
    fun rejectsUnimplementedKind() {
        assertFailsWith<UnsupportedOperationException> {
            DefaultModelProviderFactory.create(providerFactoryTestConfig(ProviderKind.LOCAL_MODEL))
        }
    }
}
