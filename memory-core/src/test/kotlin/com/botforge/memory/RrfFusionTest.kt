package com.botforge.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RrfFusionTest {

    @Test
    fun fuseSumsReciprocalRanks() {
        val fused = RrfFusion.fuse(listOf(listOf("a", "b"), listOf("b", "c")))
        assertEquals(1.0 / 61.0, fused["a"]!!, 1e-12)
        assertEquals(1.0 / 62.0 + 1.0 / 61.0, fused["b"]!!, 1e-12)
        assertEquals(1.0 / 62.0, fused["c"]!!, 1e-12)
        assertEquals(3, fused.size)
    }

    @Test
    fun rankedPrefersItemsInBothLists() {
        val ranked = RrfFusion.ranked(listOf(listOf("a", "b"), listOf("b", "c")))
        assertEquals(listOf("b", "a", "c"), ranked)
        val custom = RrfFusion.ranked(listOf(listOf("x")), k = 10)
        assertEquals(1.0 / 11.0, RrfFusion.fuse(listOf(listOf("x")), k = 10)["x"]!!, 1e-12)
        assertEquals(listOf("x"), custom)
    }

    private class StaticProvider(private val vector: FloatArray) : EmbeddingProvider {
        override val dimensions: Int = vector.size
        override suspend fun embed(text: String): FloatArray = vector
    }

    private fun memory(
        id: String,
        title: String,
        content: String,
        sessionId: String,
        importance: Double = 0.5,
        updatedAt: Long = 1_000L,
    ) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = sessionId,
        category = MemoryCategory.FACT,
        title = title,
        content = content,
        importance = importance,
        confidence = 0.9,
        sourceType = SourceType.EXPLICIT_USER,
        sourceMessageIds = listOf("m1"),
        status = MemoryStatus.ACTIVE,
        version = 1,
        supersedesId = null,
        conflictGroup = null,
        sessionId = sessionId,
        dedupKey = "",
        createdAt = updatedAt,
        updatedAt = updatedAt,
    )

    @Test
    fun retrieveFusesFtsAndVectorRankings() {
        val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "rrf")
        val dao = FakeMemoryDao()
        val sessionId = session.stableId()
        dao.insertMemory(memory("m1", "咖啡", "喜欢美式咖啡", sessionId))
        dao.insertMemory(memory("m2", "茶", "喜欢乌龙茶", sessionId))
        dao.insertMemory(memory("m3", "无关", "天气记录", sessionId))
        dao.ftsHits = mapOf("m1" to 0.9)
        dao.vectorHits = listOf("m2" to 0.99, "m1" to 0.5)

        val manager = MemoryManager(dao, ConservativeTokenCounter(), StaticProvider(floatArrayOf(1f, 0f, 0f)))
        val results = manager.retrieve(MemoryQuery(session = session, text = "咖啡", limit = 5, now = 1_000L))
        assertEquals(listOf("m1", "m2"), results.map { it.record.memoryId })
        val maxRelevance = results.first().relevance
        assertEquals(1.0, maxRelevance, 1e-9)
        assertTrue(results.all { it.relevance > 0.0 })
        assertTrue(results.none { it.record.memoryId == "m3" })
        assertTrue(results.none { it.embeddingDegraded })
    }

    @Test
    fun retrieveWithoutProviderMatchesFtsOnly() {
        val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "rrf-noprovider")
        val dao = FakeMemoryDao()
        val sessionId = session.stableId()
        dao.insertMemory(memory("m1", "咖啡", "喜欢美式咖啡", sessionId))
        dao.insertMemory(memory("m2", "茶", "喜欢乌龙茶", sessionId))
        dao.ftsHits = mapOf("m1" to 0.8)
        dao.vectorHits = listOf("m2" to 0.99)

        val manager = MemoryManager(dao)
        val results = manager.retrieve(MemoryQuery(session = session, text = "咖啡", limit = 5, now = 1_000L))
        assertEquals(listOf("m1"), results.map { it.record.memoryId })
        assertEquals(0.8, results.first().relevance, 1e-9)
    }
}
