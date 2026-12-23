package com.botforge.harness.memory.engine

import com.botforge.memory.BpeTokenCounter
import com.botforge.memory.MemoryDao
import com.botforge.memory.MemoryMessage
import com.botforge.memory.MemoryRecord
import com.botforge.memory.MessageRecord
import com.botforge.memory.SessionKey
import com.botforge.memory.SessionSummaryRecord
import com.botforge.memory.TaskContextRecord
import com.botforge.memory.TokenizerRegistry
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TokenizerWiringTest {

    private class StubMemoryDao : MemoryDao {
        override fun ensureSession(session: SessionKey, now: Long) {
            throw UnsupportedOperationException("stub")
        }

        override fun insertMessage(sessionId: String, message: MemoryMessage): MessageRecord {
            throw UnsupportedOperationException("stub")
        }

        override fun messages(sessionId: String, afterId: Long, limit: Int): List<MessageRecord> =
            throw UnsupportedOperationException("stub")

        override fun messagesUpTo(sessionId: String, afterId: Long, untilId: Long, limit: Int): List<MessageRecord> =
            throw UnsupportedOperationException("stub")

        override fun messageById(sessionId: String, messageId: String): MessageRecord? =
            throw UnsupportedOperationException("stub")

        override fun messageCount(sessionId: String, afterId: Long, untilId: Long): Int =
            throw UnsupportedOperationException("stub")

        override fun lastMessageId(sessionId: String): Long =
            throw UnsupportedOperationException("stub")

        override fun extractionWatermark(sessionId: String): Long =
            throw UnsupportedOperationException("stub")

        override fun setExtractionWatermark(sessionId: String, messageId: Long) {
            throw UnsupportedOperationException("stub")
        }

        override fun compareAndSetExtractionWatermark(sessionId: String, expected: Long, newValue: Long): Boolean =
            throw UnsupportedOperationException("stub")

        override fun insertMemory(memory: MemoryRecord): MemoryRecord =
            throw UnsupportedOperationException("stub")

        override fun mergeMemorySources(
            memoryId: String,
            sourceMessageIds: List<String>,
            confidence: Double,
            importance: Double,
            now: Long,
        ): MemoryRecord? = throw UnsupportedOperationException("stub")

        override fun updateMemory(memory: MemoryRecord): Boolean =
            throw UnsupportedOperationException("stub")

        override fun getMemory(memoryId: String): MemoryRecord? =
            throw UnsupportedOperationException("stub")

        override fun findMemoryByDedupKey(dedupKey: String): MemoryRecord? =
            throw UnsupportedOperationException("stub")

        override fun memoriesInScope(sessionId: String, includeGlobal: Boolean): List<MemoryRecord> =
            throw UnsupportedOperationException("stub")

        override fun ftsSearch(scopedIds: Collection<String>, queryText: String): Map<String, Double> =
            throw UnsupportedOperationException("stub")

        override fun countMemories(): Int =
            throw UnsupportedOperationException("stub")

        override fun insertSummary(summary: SessionSummaryRecord): SessionSummaryRecord =
            throw UnsupportedOperationException("stub")

        override fun activeSummary(sessionId: String): SessionSummaryRecord? =
            throw UnsupportedOperationException("stub")

        override fun summaryHistory(sessionId: String): List<SessionSummaryRecord> =
            throw UnsupportedOperationException("stub")

        override fun upsertTaskContext(context: TaskContextRecord): TaskContextRecord =
            throw UnsupportedOperationException("stub")

        override fun taskContext(sessionId: String): TaskContextRecord? =
            throw UnsupportedOperationException("stub")

        override fun <T> transaction(block: (MemoryDao) -> T): T = throw UnsupportedOperationException("stub")

        override fun close() {
        }
    }

    @Test
    fun createPortBindsModelToBpeTokenizer() = runBlocking<Unit> {
        try {
            MemoryEngineFactory.createPort(
                dao = StubMemoryDao(),
                modelId = "some-model",
                modelContextWindow = 4096,
            )
            val bound = TokenizerRegistry.forModel("some-model")
            assertTrue(bound is BpeTokenCounter)
            assertEquals("bpe", bound.name)
            val requested = TokenizerRegistry.counterFor("some-model", TokenizerRegistry.BPE)
            assertTrue(requested is BpeTokenCounter)
            assertEquals("bpe", requested.name)
        } finally {
            TokenizerRegistry.resetCustomizations()
        }
        assertFalse(TokenizerRegistry.forModel("some-model") is BpeTokenCounter)
    }

    @Test
    fun defaultTokenizerRemainsConservative() {
        try {
            assertEquals("conservative", TokenizerRegistry.DEFAULT)
            val default = TokenizerRegistry.get()
            assertFalse(default is BpeTokenCounter)
            assertEquals("conservative", default.name)
            assertTrue(TokenizerRegistry.known(TokenizerRegistry.BPE))
        } finally {
            TokenizerRegistry.resetCustomizations()
        }
    }
}
