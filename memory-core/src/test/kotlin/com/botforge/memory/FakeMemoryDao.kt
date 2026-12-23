package com.botforge.memory

class FakeMemoryDao : MemoryDao {

    val memories = LinkedHashMap<String, MemoryRecord>()
    val messageRows = ArrayList<MessageRecord>()
    private val watermarks = HashMap<String, Long>()
    private val sessions = HashSet<String>()
    private val summaries = HashMap<String, MutableList<SessionSummaryRecord>>()
    private val taskContexts = HashMap<String, TaskContextRecord>()
    val embeddings = HashMap<String, FloatArray>()
    val retryQueue = ArrayList<Pair<String, String>>()
    val retryAttempts = HashMap<String, Int>()
    val retryNextAttemptAt = HashMap<String, Long>()
    var mergeCalls = 0
    var ftsHits: Map<String, Double> = emptyMap()
    var vectorHits: List<Pair<String, Double>> = emptyList()
    private var nextMessageId = 1L
    private var nextSummaryId = 1L

    override fun ensureSession(session: SessionKey, now: Long) {
        sessions.add(session.stableId())
    }

    override fun insertMessage(sessionId: String, message: MemoryMessage): MessageRecord {
        val existing = messageById(sessionId, message.messageId)
        if (existing != null) return existing
        val record = MessageRecord(
            id = nextMessageId++,
            sessionId = sessionId,
            session = SessionKey.parse(sessionId),
            messageId = message.messageId,
            role = message.role,
            type = message.type,
            content = message.content,
            toolName = message.toolName,
            toolCallId = message.toolCallId,
            toolArguments = message.toolArguments,
            toolStatus = message.toolStatus,
            toolResultRef = message.toolResultRef,
            agentId = message.agentId,
            createdAt = message.createdAt,
        )
        messageRows.add(record)
        return record
    }

    override fun messages(sessionId: String, afterId: Long, limit: Int): List<MessageRecord> =
        messageRows.filter { it.sessionId == sessionId && it.id > afterId }.sortedBy { it.id }.take(limit.coerceAtLeast(1))

    override fun messagesUpTo(sessionId: String, afterId: Long, untilId: Long, limit: Int): List<MessageRecord> =
        messageRows.filter { it.sessionId == sessionId && it.id > afterId && it.id <= untilId }
            .sortedBy { it.id }.take(limit.coerceAtLeast(1))

    override fun messageById(sessionId: String, messageId: String): MessageRecord? =
        messageRows.firstOrNull { it.sessionId == sessionId && it.messageId == messageId }

    override fun messageCount(sessionId: String, afterId: Long, untilId: Long): Int =
        messageRows.count { it.sessionId == sessionId && it.id > afterId && it.id <= untilId }

    override fun lastMessageId(sessionId: String): Long =
        messageRows.filter { it.sessionId == sessionId }.maxOfOrNull { it.id } ?: 0L

    override fun extractionWatermark(sessionId: String): Long = watermarks[sessionId] ?: 0L

    override fun setExtractionWatermark(sessionId: String, messageId: Long) {
        watermarks[sessionId] = messageId
    }

    override fun compareAndSetExtractionWatermark(sessionId: String, expected: Long, newValue: Long): Boolean {
        if ((watermarks[sessionId] ?: 0L) != expected) return false
        watermarks[sessionId] = newValue
        return true
    }

    override fun insertMemory(memory: MemoryRecord): MemoryRecord {
        val key = memory.dedupKey.ifBlank {
            dedupKeyOf(memory.scope, memory.scopeId, memory.category, memory.title, memory.content)
        }
        val existing = findMemoryByDedupKey(key)
        if (existing != null && existing.memoryId != memory.memoryId && existing.status != MemoryStatus.DELETED) {
            return existing
        }
        val stored = memory.copy(dedupKey = key)
        memories[stored.memoryId] = stored
        return stored
    }

    override fun mergeMemorySources(
        memoryId: String,
        sourceMessageIds: List<String>,
        confidence: Double,
        importance: Double,
        now: Long,
    ): MemoryRecord? {
        mergeCalls++
        val existing = memories[memoryId] ?: return null
        val merged = existing.copy(
            sourceMessageIds = (existing.sourceMessageIds + sourceMessageIds).distinct(),
            confidence = maxOf(existing.confidence, confidence),
            importance = maxOf(existing.importance, importance),
            version = existing.version + 1,
            updatedAt = now,
        )
        memories[memoryId] = merged
        return merged
    }

    override fun updateMemory(memory: MemoryRecord): Boolean {
        if (!memories.containsKey(memory.memoryId)) return false
        memories[memory.memoryId] = memory
        return true
    }

    override fun getMemory(memoryId: String): MemoryRecord? = memories[memoryId]

    override fun findMemoryByDedupKey(dedupKey: String): MemoryRecord? {
        if (dedupKey.isBlank()) return null
        return memories.values.firstOrNull { it.dedupKey == dedupKey && it.status in MemoryManager.LIVE_MEMORY_STATUSES }
    }

    override fun memoriesInScope(sessionId: String, includeGlobal: Boolean): List<MemoryRecord> =
        memories.values.filter {
            it.status != MemoryStatus.DELETED && (
                (it.scope == MemoryScope.SESSION && it.scopeId == sessionId) ||
                    (includeGlobal && it.scope == MemoryScope.GLOBAL)
                )
        }.sortedByDescending { it.updatedAt }

    override fun ftsSearch(scopedIds: Collection<String>, queryText: String): Map<String, Double> =
        ftsHits.filterKeys { it in scopedIds }

    override fun countMemories(): Int = memories.size

    override fun vectorSearch(scopedIds: Collection<String>, queryVector: FloatArray, limit: Int): List<Pair<String, Double>> =
        vectorHits.filter { it.first in scopedIds }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(limit.coerceAtLeast(1))

    override fun saveEmbedding(memoryId: String, vector: FloatArray) {
        embeddings[memoryId] = vector
    }

    override fun getEmbedding(memoryId: String): FloatArray? = embeddings[memoryId]

    override fun enqueueEmbeddingRetry(memoryId: String, reason: String) {
        if (retryQueue.any { it.first == memoryId }) return
        retryAttempts.putIfAbsent(memoryId, 0)
        retryNextAttemptAt.putIfAbsent(memoryId, 0L)
        retryQueue.add(memoryId to reason)
    }

    override fun embeddingRetryCount(): Int = retryQueue.size

    override fun takeEmbeddingRetries(limit: Int, now: Long): List<Pair<String, String>> =
        retryQueue.filter { (retryNextAttemptAt[it.first] ?: 0L) <= now }.take(limit.coerceAtLeast(1))

    override fun markEmbeddingRetryFailed(memoryId: String, now: Long, delayMs: Long) {
        if (retryQueue.none { it.first == memoryId }) return
        retryAttempts[memoryId] = (retryAttempts[memoryId] ?: 0) + 1
        retryNextAttemptAt[memoryId] = now + delayMs.coerceAtLeast(0)
    }

    override fun embeddingRetryAttempts(memoryId: String): Int = retryAttempts[memoryId] ?: 0

    override fun clearEmbeddingRetry(memoryId: String) {
        retryQueue.removeAll { it.first == memoryId }
        retryAttempts.remove(memoryId)
        retryNextAttemptAt.remove(memoryId)
    }

    override fun insertSummary(summary: SessionSummaryRecord): SessionSummaryRecord {
        val list = summaries.getOrPut(summary.sessionId) { ArrayList() }
        for (i in list.indices) {
            if (list[i].isActive) list[i] = list[i].copy(isActive = false)
        }
        val saved = summary.copy(id = nextSummaryId++, version = list.size + 1, isActive = true)
        list.add(saved)
        return saved
    }

    override fun activeSummary(sessionId: String): SessionSummaryRecord? =
        summaries[sessionId]?.lastOrNull { it.isActive }

    override fun summaryHistory(sessionId: String): List<SessionSummaryRecord> =
        summaries[sessionId]?.toList() ?: emptyList()

    override fun upsertTaskContext(context: TaskContextRecord): TaskContextRecord {
        taskContexts[context.sessionId] = context
        return context
    }

    override fun taskContext(sessionId: String): TaskContextRecord? = taskContexts[sessionId]

    override fun <T> transaction(block: (MemoryDao) -> T): T = block(this)

    override fun close() {
    }
}
