package com.botforge.memory

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticDedupTest {

    private class VectorProvider(private val vectors: Map<String, FloatArray>) : EmbeddingProvider {
        override val dimensions: Int = 3
        override suspend fun embed(text: String): FloatArray? = vectors[text]
    }

    private val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "dedup")

    private fun storedMemory(id: String, content: String) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = session.stableId(),
        category = MemoryCategory.PREFERENCE,
        title = "coffee",
        content = content,
        importance = 0.5,
        confidence = 0.6,
        sourceType = SourceType.MODEL_INFERRED,
        sourceMessageIds = listOf("m1"),
        status = MemoryStatus.ACTIVE,
        version = 1,
        supersedesId = null,
        conflictGroup = null,
        sessionId = session.stableId(),
        dedupKey = "",
        createdAt = 10L,
        updatedAt = 10L,
    )

    private fun candidate(content: String, sourceIds: List<String>) = MemoryCandidate(
        category = MemoryCategory.PREFERENCE,
        title = "coffee",
        content = content,
        importance = 0.8,
        sourceType = SourceType.EXPLICIT_USER,
        sourceMessageIds = sourceIds,
    )

    @Test
    fun semanticDedupMatchesNearDuplicateAndMergesSources() = runBlocking {
        val dao = FakeMemoryDao()
        val record = dao.insertMemory(storedMemory("mem1", "user likes coffee"))
        dao.saveEmbedding(record.memoryId, floatArrayOf(1f, 0f, 0f))
        val provider = VectorProvider(
            mapOf(
                "user loves coffee" to floatArrayOf(1f, 0.01f, 0f),
                "the weather is rainy" to floatArrayOf(0f, 1f, 0f),
            )
        )
        val manager = MemoryManager(dao, ConservativeTokenCounter(), provider)

        val hit = manager.deduplicateSemantically(session, candidate("user loves coffee", listOf("m2")))
        assertEquals("mem1", hit?.memoryId)

        val unrelated = manager.deduplicateSemantically(session, candidate("the weather is rainy", listOf("m3")))
        assertNull(unrelated)

        val merged = manager.ingestDeduped(session, candidate("user loves coffee", listOf("m2")), now = 20L)
        assertEquals("mem1", merged?.memoryId)
        assertEquals(1, dao.mergeCalls)
        assertEquals(2, merged?.version)
        assertEquals(listOf("m1", "m2"), merged?.sourceMessageIds)
        assertEquals(0.95, merged!!.confidence, 1e-9)
        assertEquals(0.8, merged.importance, 1e-9)
        assertEquals(20L, merged.updatedAt)

        val miss = manager.ingestDeduped(session, candidate("the weather is rainy", listOf("m4")), now = 30L)
        assertNull(miss)
        assertEquals(1, dao.mergeCalls)
        assertTrue(dao.getMemory("mem1")!!.sourceMessageIds.contains("m2"))
    }

    @Test
    fun semanticDedupWithoutProviderReturnsNull() = runBlocking {
        val dao = FakeMemoryDao()
        val record = dao.insertMemory(storedMemory("mem1", "user likes coffee"))
        dao.saveEmbedding(record.memoryId, floatArrayOf(1f, 0f, 0f))
        val manager = MemoryManager(dao)
        assertNull(manager.deduplicateSemantically(session, candidate("user loves coffee", listOf("m2"))))
        assertNull(manager.ingestDeduped(session, candidate("user loves coffee", listOf("m2")), now = 20L))
    }
}
