package com.botforge.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

private const val SUPERSEDE_NOW = 10L
private const val QUERY_NOW = 5_000L
private const val EXPIRED_VALID_UNTIL = 1_000L
private const val FUTURE_VALID_UNTIL = 9_000L
private const val FACT_TITLE = "coffee"

class ValidityWindowTest {

    private val session = SessionKey("qq", "bot1", ChatType.PRIVATE, "validity")

    private fun candidate(content: String) = MemoryCandidate(
        category = MemoryCategory.FACT,
        title = FACT_TITLE,
        content = content,
        importance = 0.5,
        sourceType = SourceType.EXPLICIT_USER,
        sourceMessageIds = listOf("m1"),
    )

    private fun storedMemory(
        id: String,
        title: String,
        dedupKey: String,
        validUntil: Long?,
    ) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = session.stableId(),
        category = MemoryCategory.FACT,
        title = title,
        content = "$title content",
        importance = 0.9,
        confidence = 0.9,
        sourceType = SourceType.EXPLICIT_USER,
        sourceMessageIds = listOf("m1"),
        status = MemoryStatus.ACTIVE,
        version = 1,
        supersedesId = null,
        conflictGroup = null,
        sessionId = session.stableId(),
        dedupKey = dedupKey,
        createdAt = 1_000L,
        updatedAt = 1_000L,
        validUntil = validUntil,
    )

    @Test
    fun ingestSupersedeWritesBidirectionalPointers() {
        val dao = FakeMemoryDao()
        val manager = MemoryManager(dao)

        val first = manager.ingest(session, candidate("user likes coffee"), null, now = SUPERSEDE_NOW)
        assertNotNull(first)
        val second = manager.ingest(session, candidate("user prefers tea"), ConflictDecision.SUPERSEDE, now = SUPERSEDE_NOW)
        assertNotNull(second)

        val records = dao.memories.values.filter { it.title == FACT_TITLE }
        assertEquals(2, records.size)

        val older = records.first { it.status == MemoryStatus.SUPERSEDED }
        val newer = records.first { it.status == MemoryStatus.ACTIVE }

        assertEquals(newer.memoryId, older.supersededById)
        assertNotNull(older.validUntil)
        assertEquals(SUPERSEDE_NOW, older.validUntil!!)
        assertEquals(older.memoryId, newer.supersedesId)
        assertEquals(older.memoryId, first!!.memoryId)
        assertEquals(newer.memoryId, second!!.memoryId)
    }

    @Test
    fun retrieveSkipsRecordsPastValidUntil() {
        val dao = FakeMemoryDao()
        dao.insertMemory(storedMemory("keep", "咖啡", "k1", null))
        dao.insertMemory(storedMemory("expired", "茶", "k2", EXPIRED_VALID_UNTIL))
        dao.ftsHits = mapOf("keep" to 0.9, "expired" to 0.5)
        val manager = MemoryManager(dao)

        val results = manager.retrieve(
            MemoryQuery(
                session = session,
                text = "咖啡",
                statuses = setOf(MemoryStatus.ACTIVE),
                now = QUERY_NOW,
                limit = 10,
            )
        )
        assertEquals(listOf("keep"), results.map { it.record.memoryId })
    }

    @Test
    fun retrieveKeepsRecordsWhoseValidUntilIsInTheFuture() {
        val dao = FakeMemoryDao()
        dao.insertMemory(storedMemory("keep", "咖啡", "k1", null))
        dao.insertMemory(storedMemory("future", "茶", "k2", FUTURE_VALID_UNTIL))
        dao.ftsHits = mapOf("keep" to 0.9, "future" to 0.5)
        val manager = MemoryManager(dao)

        val results = manager.retrieve(
            MemoryQuery(
                session = session,
                text = "咖啡",
                statuses = setOf(MemoryStatus.ACTIVE),
                now = QUERY_NOW,
                limit = 10,
            )
        )
        assertEquals(setOf("keep", "future"), results.map { it.record.memoryId }.toSet())
    }
}
