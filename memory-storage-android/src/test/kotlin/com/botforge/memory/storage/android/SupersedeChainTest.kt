package com.botforge.memory.storage.android

import android.content.Context
import com.botforge.memory.MemoryCategory
import com.botforge.memory.MemoryRecord
import com.botforge.memory.MemoryScope
import com.botforge.memory.MemoryStatus
import com.botforge.memory.SourceType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class SupersedeChainTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("supersede_test.db")
        context.deleteDatabase("legacy_v3.db")
    }

    @After
    fun tearDown() {
        context.deleteDatabase("supersede_test.db")
        context.deleteDatabase("legacy_v3.db")
    }

    private fun record(id: String, sessionId: String, status: MemoryStatus = MemoryStatus.ACTIVE) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = sessionId,
        category = MemoryCategory.FACT,
        title = "城市",
        content = "上海",
        importance = 0.8,
        confidence = 0.9,
        sourceType = SourceType.EXPLICIT_USER,
        sourceMessageIds = listOf("m1"),
        status = status,
        version = 1,
        supersedesId = null,
        conflictGroup = null,
        sessionId = sessionId,
        dedupKey = "",
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun supersedeFieldsPersist() {
        val dao = AndroidMemoryDao(context, "supersede_test.db")
        val sessionId = "qq|bot1|PRIVATE|chain"
        val inserted = dao.insertMemory(record("a1", sessionId))
        assertNull(inserted.validUntil)
        assertNull(inserted.supersededById)

        val retired = inserted.copy(
            status = MemoryStatus.SUPERSEDED,
            validUntil = 500L,
            supersededById = "a2",
            version = 2,
            updatedAt = 500L,
        )
        assertTrue(dao.updateMemory(retired))
        val reloaded = dao.getMemory("a1")
        assertNotNull(reloaded)
        assertEquals(MemoryStatus.SUPERSEDED, reloaded!!.status)
        assertEquals(500L, reloaded.validUntil)
        assertEquals("a2", reloaded.supersededById)

        val replacement = dao.insertMemory(
            record("a2", sessionId).copy(content = "北京", supersedesId = "a1", createdAt = 500L, updatedAt = 500L)
        )
        assertEquals("a1", replacement.supersedesId)
        assertEquals(2, dao.memoriesInScope(sessionId, false).size)
        assertEquals("a2", dao.getMemory("a2")?.memoryId)
        dao.close()
    }

    @Test
    fun migrationFromVersion3AddsSupersedeColumns() {
        val dbName = "legacy_v3.db"
        val raw = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        raw.execSQL(
            """CREATE TABLE memories (
                memory_id TEXT PRIMARY KEY,
                scope TEXT NOT NULL,
                scope_id TEXT NOT NULL,
                session_id TEXT NOT NULL,
                category TEXT NOT NULL,
                title TEXT NOT NULL,
                content TEXT NOT NULL,
                importance REAL NOT NULL,
                confidence REAL NOT NULL,
                source_type TEXT NOT NULL,
                source_message_ids TEXT NOT NULL,
                status TEXT NOT NULL,
                version INTEGER NOT NULL,
                supersedes_id TEXT,
                conflict_group TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                dedup_key TEXT NOT NULL DEFAULT ''
            )"""
        )
        raw.execSQL("CREATE TABLE sessions (session_id TEXT PRIMARY KEY, platform TEXT NOT NULL, bot_account_id TEXT NOT NULL, chat_type TEXT NOT NULL, chat_id TEXT NOT NULL, created_at INTEGER NOT NULL, last_active_at INTEGER NOT NULL, extraction_watermark INTEGER NOT NULL DEFAULT 0)")
        raw.version = 3
        raw.close()

        val dao = AndroidMemoryDao(context, dbName)
        val probe = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        var hasValidUntil = false
        var hasSupersededBy = false
        probe.rawQuery("PRAGMA table_info(memories)", null).use { c ->
            while (c.moveToNext()) {
                val name = c.getString(c.getColumnIndexOrThrow("name"))
                if (name == "valid_until") hasValidUntil = true
                if (name == "superseded_by_id") hasSupersededBy = true
            }
        }
        assertTrue("valid_until column must exist after v3 migration", hasValidUntil)
        assertTrue("superseded_by_id column must exist after v3 migration", hasSupersededBy)
        var hasEmbeddings = false
        var hasRetryQueue = false
        probe.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0)
                if (name == "memory_embeddings") hasEmbeddings = true
                if (name == "embedding_retry_queue") hasRetryQueue = true
            }
        }
        assertTrue(hasEmbeddings)
        assertTrue(hasRetryQueue)
        var hasAttempts = false
        var hasNextAttemptAt = false
        probe.rawQuery("PRAGMA table_info(embedding_retry_queue)", null).use { c ->
            while (c.moveToNext()) {
                val name = c.getString(c.getColumnIndexOrThrow("name"))
                if (name == "attempts") hasAttempts = true
                if (name == "next_attempt_at") hasNextAttemptAt = true
            }
        }
        assertTrue("attempts column must exist on embedding_retry_queue", hasAttempts)
        assertTrue("next_attempt_at column must exist on embedding_retry_queue", hasNextAttemptAt)
        probe.close()

        val sessionId = "qq|bot1|PRIVATE|v3"
        dao.insertMemory(record("b1", sessionId).copy(validUntil = 900L, supersededById = "b2"))
        val stored = dao.getMemory("b1")
        assertEquals(900L, stored?.validUntil)
        assertEquals("b2", stored?.supersededById)
        dao.close()
    }

    @Test
    fun embeddingsRoundTripAndVectorSearch() {
        val dao = AndroidMemoryDao(context, "supersede_test.db")
        dao.saveEmbedding("e1", floatArrayOf(1f, 0f, 0f))
        dao.saveEmbedding("e2", floatArrayOf(0f, 1f, 0f))
        assertEquals(3, dao.getEmbedding("e1")?.size)
        val hits = dao.vectorSearch(listOf("e1", "e2"), floatArrayOf(1f, 0f, 0f), limit = 5)
        assertEquals(listOf("e1"), hits.map { it.first })
        assertTrue(hits.first().second > 0.0)
        assertNull(dao.getEmbedding("missing"))
        dao.close()
    }

    @Test
    fun retryQueueRowsAreCounted() {
        val dao = AndroidMemoryDao(context, "supersede_test.db")
        assertEquals(0, dao.embeddingRetryCount())
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        dao.enqueueEmbeddingRetry("m2", "query_embedding_failed")
        assertEquals(2, dao.embeddingRetryCount())
        dao.close()
    }

    @Test
    fun retryQueueBackoffHidesRowUntilNextAttempt() {
        val dao = AndroidMemoryDao(context, "supersede_test.db")
        dao.enqueueEmbeddingRetry("m1", "query_embedding_failed")
        assertEquals(listOf("m1" to "query_embedding_failed"), dao.takeEmbeddingRetries(20, 10_000L))
        assertEquals(0, dao.embeddingRetryAttempts("m1"))

        dao.markEmbeddingRetryFailed("m1", 10_000L, 60_000L)
        assertEquals(1, dao.embeddingRetryAttempts("m1"))
        assertEquals(1, dao.embeddingRetryCount())
        assertTrue(dao.takeEmbeddingRetries(20, 10_000L).isEmpty())
        assertTrue(dao.takeEmbeddingRetries(20, 69_999L).isEmpty())
        assertEquals(listOf("m1" to "query_embedding_failed"), dao.takeEmbeddingRetries(20, 70_000L))

        dao.markEmbeddingRetryFailed("m1", 70_000L, 120_000L)
        assertEquals(2, dao.embeddingRetryAttempts("m1"))
        assertEquals(listOf("m1" to "query_embedding_failed"), dao.takeEmbeddingRetries(20, 190_000L))

        dao.clearEmbeddingRetry("m1")
        assertEquals(0, dao.embeddingRetryCount())
        assertEquals(0, dao.embeddingRetryAttempts("m1"))
        dao.close()
    }
}
