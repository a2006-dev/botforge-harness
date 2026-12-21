package com.botforge.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingFallbackTest {

    private class NullProvider : EmbeddingProvider {
        override val dimensions: Int = 3
        override suspend fun embed(text: String): FloatArray? = null
    }

    private val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "fallback")

    private fun record(id: String, sessionId: String) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = sessionId,
        category = MemoryCategory.FACT,
        title = "咖啡-$id",
        content = "喜欢美式咖啡-$id",
        importance = 0.7,
        confidence = 0.9,
        sourceType = SourceType.EXPLICIT_USER,
        sourceMessageIds = listOf("m1"),
        status = MemoryStatus.ACTIVE,
        version = 1,
        supersedesId = null,
        conflictGroup = null,
        sessionId = sessionId,
        dedupKey = "",
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

    @Test
    fun providerFailureDegradesToFtsAndEnqueuesRetry() {
        val dao = FakeMemoryDao()
        val sessionId = session.stableId()
        dao.insertMemory(record("m1", sessionId))
        dao.insertMemory(record("m2", sessionId))
        dao.ftsHits = mapOf("m1" to 0.9, "m2" to 0.2)
        val manager = MemoryManager(dao, ConservativeTokenCounter(), NullProvider())

        val results = manager.retrieve(MemoryQuery(session = session, text = "咖啡", limit = 5, now = 1_000L))
        assertEquals(listOf("m1", "m2"), results.map { it.record.memoryId })
        assertTrue(results.all { it.embeddingDegraded })
        assertEquals(0.9, results.first().relevance, 1e-9)
        assertEquals(2, dao.embeddingRetryCount())
        assertTrue(dao.retryQueue.all { it.second == "query_embedding_failed" })
        assertEquals(setOf("m1", "m2"), dao.retryQueue.map { it.first }.toSet())
    }

    @Test
    fun retryQueueIsBoundedToTwentyMemories() {
        val dao = FakeMemoryDao()
        val sessionId = session.stableId()
        for (i in 1..25) dao.insertMemory(record("m$i", sessionId))
        dao.ftsHits = mapOf("m1" to 1.0)
        val manager = MemoryManager(dao, ConservativeTokenCounter(), NullProvider())

        manager.retrieve(MemoryQuery(session = session, text = "咖啡", limit = 5, now = 1_000L))
        assertEquals(20, dao.embeddingRetryCount())
    }

    @Test
    fun noProviderLeavesDegradedFlagFalse() {
        val dao = FakeMemoryDao()
        val sessionId = session.stableId()
        dao.insertMemory(record("m1", sessionId))
        dao.ftsHits = mapOf("m1" to 0.9)
        val manager = MemoryManager(dao, ConservativeTokenCounter())

        val results = manager.retrieve(MemoryQuery(session = session, text = "咖啡", limit = 5, now = 1_000L))
        assertEquals(1, results.size)
        assertFalse(results.first().embeddingDegraded)
        assertEquals(0, dao.embeddingRetryCount())
    }
}
