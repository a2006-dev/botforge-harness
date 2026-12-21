package com.botforge.memory

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class RetryTrackingDao(private val delegate: FakeMemoryDao = FakeMemoryDao()) : MemoryDao by delegate {

    private val queue = ArrayList<Pair<String, String>>()

    override fun enqueueEmbeddingRetry(memoryId: String, reason: String) {
        queue.add(memoryId to reason)
    }

    override fun embeddingRetryCount(): Int = queue.size

    override fun takeEmbeddingRetries(limit: Int): List<Pair<String, String>> =
        queue.take(limit.coerceAtLeast(1))

    override fun clearEmbeddingRetry(memoryId: String) {
        queue.removeAll { it.first == memoryId }
    }

    fun queued(): List<Pair<String, String>> = queue.toList()
}

class EmbeddingRetryDrainTest {

    private val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "retry-drain")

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
        val dao = RetryTrackingDao()
        val provider = LocalHashEmbeddingProvider()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        assertEquals(1, dao.embeddingRetryCount())

        val manager = MemoryManager(dao, ConservativeTokenCounter(), provider)
        val drained = manager.drainEmbeddingRetries(20)

        assertEquals(1, drained)
        val stored = dao.getEmbedding("m1")
        assertNotNull(stored)
        assertEquals(provider.dimensions, stored!!.size)
        assertEquals(0, dao.embeddingRetryCount())
        assertTrue(dao.queued().isEmpty())
    }

    @Test
    fun drainWithoutProviderLeavesQueueUntouched() = runBlocking {
        val dao = RetryTrackingDao()
        dao.insertMemory(record("m1", "喜欢美式咖啡 every morning"))
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")

        val manager = MemoryManager(dao, ConservativeTokenCounter())
        val drained = manager.drainEmbeddingRetries(20)

        assertEquals(0, drained)
        assertNull(dao.getEmbedding("m1"))
        assertEquals(1, dao.embeddingRetryCount())
        assertEquals(listOf("m1" to "query_embedding_failed"), dao.queued())
    }

    @Test
    fun drainSkipsMissingMemoryAndClearsIt() = runBlocking {
        val dao = RetryTrackingDao()
        dao.enqueueEmbeddingRetry("ghost", "query_embedding_failed")

        val manager = MemoryManager(dao, ConservativeTokenCounter(), LocalHashEmbeddingProvider())
        val drained = manager.drainEmbeddingRetries(20)

        assertEquals(0, drained)
        assertNull(dao.getEmbedding("ghost"))
        assertEquals(0, dao.embeddingRetryCount())
        assertTrue(dao.queued().isEmpty())
    }
}
