package com.botforge.memory

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IngestDedupedWritePathTest {

    private class NoConflictResolver : MemoryConflictResolver {
        override suspend fun resolve(existing: MemoryRecord, candidate: MemoryCandidate): ConflictDecision =
            ConflictDecision.NO_CONFLICT
    }

    private class FixedExtractor(private val candidates: List<MemoryCandidate>) : MemoryExtractor {
        override suspend fun extract(input: ExtractionInput): List<MemoryCandidate> = candidates
    }

    private val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "deduped-write")

    private val storedContent = "I like coffee every morning"
    private val nearDuplicateContent = "I like coffee every morning."

    private fun storedMemory(id: String) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = session.stableId(),
        category = MemoryCategory.FACT,
        title = "coffee",
        content = storedContent,
        importance = 0.5,
        confidence = 0.6,
        sourceType = SourceType.ASSISTANT_DERIVED,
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

    private fun candidate(content: String) = MemoryCandidate(
        category = MemoryCategory.FACT,
        title = "coffee",
        content = content,
        importance = 0.3,
        sourceType = SourceType.MODEL_INFERRED,
        sourceMessageIds = listOf("m2"),
    )

    private fun seed(dao: FakeMemoryDao): String {
        val stored = dao.insertMemory(storedMemory("mem-existing"))
        dao.insertMessage(
            session.stableId(),
            MemoryMessage(role = MessageRole.USER, content = "记住我每天喝咖啡", messageId = "m2"),
        )
        return stored.memoryId
    }

    private fun engineFor(
        dao: FakeMemoryDao,
        provider: EmbeddingProvider?,
    ) = MemoryEngines.create(
        dao = dao,
        config = EngineConfig(modelId = "mock"),
        memoryExtractor = FixedExtractor(listOf(candidate(nearDuplicateContent))),
        conflictResolver = NoConflictResolver(),
        embeddingProvider = provider,
    )

    @Test
    fun extractWithProviderMergesSemanticDuplicates() = runBlocking {
        val dao = FakeMemoryDao()
        val existingId = seed(dao)
        val provider = LocalHashEmbeddingProvider()
        dao.saveEmbedding(existingId, provider.embed(storedContent))

        val engine = engineFor(dao, provider)
        val records = engine.extractMemories(session, "mock")

        assertEquals(1, dao.memories.size)
        assertEquals(1, dao.mergeCalls)
        assertEquals(1, records.size)
        assertEquals(existingId, records[0].memoryId)

        val merged = dao.getMemory(existingId)!!
        assertEquals(0.6, merged.confidence, 1e-9)
        assertEquals(0.5, merged.importance, 1e-9)
        assertEquals(2, merged.version)
        assertEquals(listOf("m1", "m2"), merged.sourceMessageIds)
        assertTrue(dao.retryQueue.isEmpty())
    }

    @Test
    fun extractWithoutProviderStillInserts() = runBlocking {
        val dao = FakeMemoryDao()
        val existingId = seed(dao)

        val engine = engineFor(dao, null)
        val records = engine.extractMemories(session, "mock")

        assertEquals(2, dao.memories.size)
        assertEquals(0, dao.mergeCalls)
        assertEquals(1, records.size)
        assertNotEquals(existingId, records[0].memoryId)
        assertEquals(nearDuplicateContent, records[0].content)
        assertEquals(MemoryStatus.ACTIVE, records[0].status)
        assertEquals(0.45, records[0].confidence, 1e-9)
        assertEquals(0.3, records[0].importance, 1e-9)
        assertEquals(1, dao.getMemory(existingId)!!.version)
    }
}
