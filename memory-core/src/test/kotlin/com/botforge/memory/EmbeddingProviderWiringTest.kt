package com.botforge.memory

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class EmbeddingProviderWiringTest {

    private val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "wiring")

    private fun record(id: String, title: String, content: String) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = session.stableId(),
        category = MemoryCategory.FACT,
        title = title,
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

    private fun norm(vector: FloatArray): Double {
        var sum = 0.0
        for (v in vector) sum += v.toDouble() * v.toDouble()
        return sqrt(sum)
    }

    @Test
    fun localHashEmbeddingProviderIsDeterministicAndNormalized() = runBlocking {
        val provider = LocalHashEmbeddingProvider()
        assertEquals(384, provider.dimensions)

        val first = provider.embed("喜欢美式咖啡 every morning")
        val second = provider.embed("喜欢美式咖啡 every morning")
        assertEquals(384, first.size)
        assertEquals(384, second.size)
        for (i in first.indices) assertEquals(first[i].toDouble(), second[i].toDouble(), 0.0)
        assertEquals(1.0, norm(first), 1e-4)

        val blank = provider.embed("   ")
        assertEquals(384, blank.size)
        assertTrue(norm(blank).isFinite())
        assertEquals(1.0, norm(blank), 1e-4)
    }

    @Test
    fun retrieveUsesVectorPathWhenProviderIsWired() {
        val dao = FakeMemoryDao()
        dao.insertMemory(record("m1", "咖啡", "喜欢美式咖啡"))
        dao.insertMemory(record("m2", "茶", "喜欢乌龙茶"))
        dao.ftsHits = emptyMap()
        dao.vectorHits = listOf("m2" to 0.99)

        val manager = MemoryManager(dao, ConservativeTokenCounter(), LocalHashEmbeddingProvider())
        val results = manager.retrieve(
            MemoryQuery(
                session = session, text = "喜欢乌龙茶",
                statuses = setOf(MemoryStatus.ACTIVE), limit = 10, now = 1_000L,
            )
        )
        assertTrue(results.isNotEmpty())
        assertTrue(results.map { it.record.memoryId }.contains("m2"))
        assertTrue(results.none { it.embeddingDegraded })

        val ftsOnly = MemoryManager(dao, ConservativeTokenCounter())
        val ftsResults = ftsOnly.retrieve(
            MemoryQuery(
                session = session, text = "喜欢乌龙茶",
                statuses = setOf(MemoryStatus.ACTIVE), limit = 10, now = 1_000L,
            )
        )
        assertTrue(ftsResults.isEmpty())
    }

    @Test
    fun orchestratorAcceptsAndForwardsProvider() = runBlocking {
        val dao = FakeMemoryDao()
        dao.insertMemory(record("m1", "咖啡", "喜欢美式咖啡"))
        val engine = MemoryEngines.create(
            dao = dao,
            config = EngineConfig(modelId = "mock"),
            embeddingProvider = LocalHashEmbeddingProvider(),
        )
        val wired = engine.retrieve(MemoryQuery(session = session, text = "咖啡", limit = 5, now = 1_000L))
        assertTrue(wired.isEmpty())

        val plain = MemoryEngines.create(dao = dao, config = EngineConfig(modelId = "mock"))
        val ftsOnly = plain.retrieve(MemoryQuery(session = session, text = "咖啡", limit = 5, now = 1_000L))
        assertTrue(ftsOnly.isEmpty())
    }
}
