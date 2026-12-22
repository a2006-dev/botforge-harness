package com.botforge.memory

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextPackingBudgetTest {

    private class PerCharCounter : TokenCounter {
        override val name: String = "perchar"
        override fun count(text: String): Int = text.length
    }

    private val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "packing-budget")

    private fun memory(index: Int) = MemoryRecord(
        memoryId = "mem-$index",
        scope = MemoryScope.SESSION,
        scopeId = session.stableId(),
        category = MemoryCategory.FACT,
        title = "title-$index",
        content = "x".repeat(200),
        importance = 0.5,
        confidence = 0.9,
        sourceType = SourceType.EXPLICIT_USER,
        sourceMessageIds = listOf("m1"),
        status = MemoryStatus.ACTIVE,
        version = 1,
        supersedesId = null,
        conflictGroup = null,
        sessionId = session.stableId(),
        dedupKey = "",
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

    private fun message(index: Int) = MemoryMessage(
        role = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
        content = "turn $index " + "lorem ipsum dolor sit amet ".repeat(8),
        messageId = "msg-$index",
        createdAt = 1_000L + index,
    )

    @Test
    fun registeredModelTokenizerIsUsedForPacking() = runBlocking {
        val dao = FakeMemoryDao()
        val manager = MemoryManager(dao, ConservativeTokenCounter())
        val contextManager = ContextManager(SuspendMemoryDao(dao), manager)
        val counter = PerCharCounter()
        try {
            TokenizerRegistry.registerForModel("packing-model", counter)

            val registered = contextManager.buildContext(
                ContextRequest(
                    session = session,
                    currentUserMessage = "hello world",
                    modelContextWindow = 8192,
                    maxOutputTokens = 0,
                    modelId = "packing-model",
                    tokenBudget = 4000,
                )
            )
            assertEquals("perchar", registered.tokenizer)
            assertEquals(counter.count(registered.renderedPrompt), registered.estimatedRequestTokens)
            assertEquals(11, registered.budget.currentUserTokens)
            assertTrue(
                ConservativeTokenCounter().count(registered.renderedPrompt) != registered.estimatedRequestTokens,
            )

            val unregistered = contextManager.buildContext(
                ContextRequest(
                    session = session,
                    currentUserMessage = "hello world",
                    modelContextWindow = 8192,
                    maxOutputTokens = 0,
                    modelId = "plain-model",
                    tokenBudget = 4000,
                )
            )
            assertEquals("conservative", unregistered.tokenizer)
            assertEquals(
                ConservativeTokenCounter().count(unregistered.renderedPrompt),
                unregistered.estimatedRequestTokens,
            )
            assertEquals(3, unregistered.budget.currentUserTokens)
            assertTrue(unregistered.estimatedRequestTokens < registered.estimatedRequestTokens)
        } finally {
            TokenizerRegistry.resetCustomizations()
        }
    }

    @Test
    fun packingNeverExceedsBudget() = runBlocking {
        val dao = FakeMemoryDao()
        for (i in 1..12) dao.insertMemory(memory(i))
        for (i in 1..40) dao.insertMessage(session.stableId(), message(i))
        val manager = MemoryManager(dao, ConservativeTokenCounter())
        val contextManager = ContextManager(SuspendMemoryDao(dao), manager)

        val result = contextManager.buildContext(
            ContextRequest(
                session = session,
                currentUserMessage = "summary please",
                modelContextWindow = 8192,
                maxOutputTokens = 100,
                modelId = "plain-model",
                tokenBudget = 600,
                longTermMemoryLimit = 6,
            )
        )

        assertEquals(600, result.budget.contextWindow)
        assertEquals(500, result.budget.usableContextBudget)
        assertTrue(result.status != ContextStatus.BUDGET_INSUFFICIENT)
        assertTrue(result.estimatedRequestTokens <= result.budget.usableContextBudget)
        assertTrue(result.estimatedRequestTokens <= result.budget.contextWindow)
        assertTrue(result.contextUsage <= 1.0 + 1e-9)
    }
}
