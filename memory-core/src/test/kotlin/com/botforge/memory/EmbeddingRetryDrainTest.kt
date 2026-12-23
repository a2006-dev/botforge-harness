package com.botforge.memory

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingRetryDrainTest {

    private val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "retry-drain")

    private class FailingProvider : EmbeddingProvider {
        override val dimensions: Int = 3
        override suspend fun embed(text: String): FloatArray? = null
    }

    private fun record(id: String, content: String) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = session.stableId(),
        category = MemoryCategory.FACT,
        title = "fact-$id",
        content = content,
        importance = 0.7,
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

    @Test
    fun drainIndexesQueuedMemoriesAndClearsQueue() = runBlocking {
        val dao = FakeMemoryDao()
        val provider = LocalHashEmbeddingProvider()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        assertEquals(1, dao.embeddingRetryCount())

        val manager = MemoryManager(dao, ConservativeTokenCounter(), provider)
        val drained = manager.drainEmbeddingRetries(20, 10_000L)

        assertEquals(1, drained)
        val stored = dao.getEmbedding("m1")
        assertNotNull(stored)
        assertEquals(provider.dimensions, stored!!.size)
        assertEquals(0, dao.embeddingRetryCount())
        assertTrue(dao.retryQueue.isEmpty())
        assertEquals(0, dao.embeddingRetryAttempts("m1"))
    }

    @Test
    fun drainWithoutProviderLeavesQueueUntouched() = runBlocking {
        val dao = FakeMemoryDao()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")

        val manager = MemoryManager(dao, ConservativeTokenCounter())
        val drained = manager.drainEmbeddingRetries(20, 10_000L)

        assertEquals(0, drained)
        assertNull(dao.getEmbedding("m1"))
        assertEquals(1, dao.embeddingRetryCount())
        assertEquals(listOf("m1" to "query_embedding_failed"), dao.retryQueue.toList())
        assertEquals(0, dao.embeddingRetryAttempts("m1"))
    }

    @Test
    fun drainSkipsMissingMemoryAndClearsIt() = runBlocking {
        val dao = FakeMemoryDao()
        dao.enqueueEmbeddingRetry("ghost", "query_embedding_failed")

        val manager = MemoryManager(dao, ConservativeTokenCounter(), LocalHashEmbeddingProvider())
        val drained = manager.drainEmbeddingRetries(20, 10_000L)

        assertEquals(0, drained)
        assertNull(dao.getEmbedding("ghost"))
        assertEquals(0, dao.embeddingRetryCount())
        assertTrue(dao.retryQueue.isEmpty())
    }

    @Test
    fun failedAttemptIncrementsAttemptsAndBacksOff() = runBlocking {
        val dao = FakeMemoryDao()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        val manager = MemoryManager(dao, ConservativeTokenCounter(), FailingProvider())

        val drained = manager.drainEmbeddingRetries(20, 1_000_000L)

        assertEquals(0, drained)
        assertEquals(1, dao.embeddingRetryCount())
        assertEquals(1, dao.embeddingRetryAttempts("m1"))
        assertEquals(1_000_000L + MemoryManager.EMBEDDING_RETRY_BASE_DELAY_MS, dao.retryNextAttemptAt["m1"])
        assertTrue(dao.takeEmbeddingRetries(20, 1_000_000L).isEmpty())
        assertEquals(1, dao.takeEmbeddingRetries(20, 1_000_000L + MemoryManager.EMBEDDING_RETRY_BASE_DELAY_MS).size)

        manager.drainEmbeddingRetries(20, 1_000_000L)
        assertEquals(1, dao.embeddingRetryAttempts("m1"))

        manager.drainEmbeddingRetries(20, 1_000_000L + MemoryManager.EMBEDDING_RETRY_BASE_DELAY_MS)
        assertEquals(2, dao.embeddingRetryAttempts("m1"))
        assertEquals(
            1_000_000L + MemoryManager.EMBEDDING_RETRY_BASE_DELAY_MS * 3,
            dao.retryNextAttemptAt["m1"],
        )
    }

    @Test
    fun retryQueueIsDroppedAfterMaxAttempts() = runBlocking {
        val dao = FakeMemoryDao()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        val manager = MemoryManager(dao, ConservativeTokenCounter(), FailingProvider())

        var now = 5_000_000L
        for (i in 1 until MemoryManager.MAX_EMBEDDING_RETRY_ATTEMPTS) {
            manager.drainEmbeddingRetries(20, now)
            assertEquals(i, dao.embeddingRetryAttempts("m1"))
            assertEquals(1, dao.embeddingRetryCount())
            now = dao.retryNextAttemptAt.getValue("m1")
        }
        manager.drainEmbeddingRetries(20, now)

        assertEquals(0, dao.embeddingRetryCount())
        assertTrue(dao.retryQueue.isEmpty())
        assertEquals(0, dao.embeddingRetryAttempts("m1"))

        manager.drainEmbeddingRetries(20, now + 10_000_000L)
        assertEquals(0, dao.embeddingRetryCount())
        assertNull(dao.getEmbedding("m1"))
    }

    @Test
    fun backoffUsesExistingAttemptCount() = runBlocking {
        val dao = FakeMemoryDao()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        dao.retryAttempts["m1"] = 1
        val manager = MemoryManager(dao, ConservativeTokenCounter(), FailingProvider())

        manager.drainEmbeddingRetries(20, 1_000L)

        assertEquals(2, dao.embeddingRetryAttempts("m1"))
        assertEquals(1_000L + MemoryManager.EMBEDDING_RETRY_BASE_DELAY_MS * 2, dao.retryNextAttemptAt["m1"])
    }

    @Test
    fun backoffDoublesPerAttempt() = runBlocking {
        val dao = FakeMemoryDao()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        dao.retryAttempts["m1"] = 3
        val manager = MemoryManager(dao, ConservativeTokenCounter(), FailingProvider())

        manager.drainEmbeddingRetries(20, 7_000L)

        assertEquals(4, dao.embeddingRetryAttempts("m1"))
        assertEquals(1, dao.embeddingRetryCount())
        assertEquals(7_000L + MemoryManager.EMBEDDING_RETRY_BASE_DELAY_MS * 8, dao.retryNextAttemptAt["m1"])
    }

    @Test
    fun drainIndexesAllReadyEntries() = runBlocking {
        val dao = FakeMemoryDao()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.insertMemory(record("m2", "喜欢拿铁 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        dao.enqueueEmbeddingRetry("m2", "query_embedding_failed")
        val manager = MemoryManager(dao, ConservativeTokenCounter(), LocalHashEmbeddingProvider())

        val drained = manager.drainEmbeddingRetries(20, 10_000L)

        assertEquals(2, drained)
        assertEquals(0, dao.embeddingRetryCount())
        assertNotNull(dao.getEmbedding("m1"))
        assertNotNull(dao.getEmbedding("m2"))
    }
}
