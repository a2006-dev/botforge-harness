package com.botforge.memory

interface TokenCounter {
    val name: String
    fun count(text: String): Int
}

class ConservativeTokenCounter(override val name: String = "conservative") : TokenCounter {
    override fun count(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0
        var other = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (isCjk(cp)) cjk++ else other++
        }
        return cjk + (other + 3) / 4
    }

    private fun isCjk(cp: Int): Boolean =
        cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x3000..0x30FF ||
            cp in 0xAC00..0xD7AF || cp in 0xF900..0xFAFF || cp in 0x20000..0x2A6DF
}

class BpeTokenCounter(override val name: String = "bpe") : TokenCounter {
    override fun count(text: String): Int {
        if (text.isEmpty()) return 0
        var total = 0
        val ascii = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (cp in 0x20..0x7E) {
                ascii.append(cp.toChar())
            } else {
                if (ascii.isNotEmpty()) {
                    total += countAscii(ascii.toString())
                    ascii.setLength(0)
                }
                total += 1
            }
        }
        if (ascii.isNotEmpty()) total += countAscii(ascii.toString())
        return total
    }

    private fun countAscii(segment: String): Int {
        if (segment.length <= MAX_CHUNK) return countChunk(segment)
        var total = 0
        var start = 0
        while (start < segment.length) {
            var end = minOf(start + MAX_CHUNK, segment.length)
            if (end < segment.length) {
                var cut = end
                while (cut > start && segment[cut - 1] != ' ') cut--
                if (cut > start) end = cut
            }
            total += countChunk(segment.substring(start, end))
            start = end
        }
        return total
    }

    private fun countChunk(chunk: String): Int {
        if (chunk.isEmpty()) return 0
        if (chunk.length == 1) return 1
        var tokens = ArrayList<String>(chunk.length)
        for (ch in chunk) tokens.add(ch.toString())
        while (tokens.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestKey: String? = null
            var i = 0
            while (i < tokens.size - 1) {
                val key = tokens[i] + SEP + tokens[i + 1]
                val rank = MERGE_RANK[key]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestKey = key
                }
                i++
            }
            val key = bestKey ?: break
            val merged = ArrayList<String>(tokens.size)
            var j = 0
            while (j < tokens.size) {
                if (j < tokens.size - 1 && tokens[j] + SEP + tokens[j + 1] == key) {
                    merged.add(tokens[j] + tokens[j + 1])
                    j += 2
                } else {
                    merged.add(tokens[j])
                    j++
                }
            }
            tokens = merged
        }
        return tokens.size
    }

    companion object {
        private const val MAX_CHUNK = 1024
        private const val SEP = "\u0000"

        val MERGE_RULES: List<Pair<String, String>> = listOf(
            "t" to "h",
            "i" to "n",
            "e" to "r",
            "a" to "n",
            "r" to "e",
            "o" to "n",
            "a" to "t",
            "e" to "n",
            "n" to "d",
            "t" to "i",
            "e" to "s",
            "o" to "r",
            "t" to "e",
            "o" to "f",
            "e" to "d",
            "i" to "s",
            "i" to "t",
            "a" to "l",
            "a" to "r",
            "s" to "t",
            "t" to "o",
            "n" to "t",
            "n" to "g",
            "s" to "e",
            "h" to "a",
            "a" to "s",
            "o" to "u",
            "i" to "o",
            "l" to "e",
            "v" to "e",
            "c" to "o",
            "m" to "e",
            "d" to "e",
            "h" to "i",
            "r" to "i",
            "r" to "o",
            "i" to "c",
            "n" to "e",
            "e" to "a",
            "r" to "a",
            "c" to "e",
            "l" to "i",
            "c" to "h",
            "l" to "l",
            "b" to "e",
            "m" to "a",
            "s" to "i",
            "o" to "m",
            "u" to "r",
            "p" to "r",
            "p" to "l",
            "t" to "r",
            "s" to "h",
            "w" to "h",
            "c" to "k",
            "q" to "u",
            "e" to "x",
            "u" to "n",
            "u" to "p",
            "f" to "r",
            "w" to "i",
            "s" to "s",
            "a" to "b",
            "o" to "w",
            "a" to "y",
            "o" to "y",
            "e" to "y",
            "a" to "g",
            "i" to "g",
            "o" to "g",
            "u" to "g",
            "g" to "s",
            "a" to "m",
            "i" to "m",
            "u" to "m",
            "o" to "p",
            "i" to "p",
            "a" to "p",
            "e" to "p",
            "i" to "l",
            "o" to "l",
            "u" to "l",
            "i" to "d",
            "o" to "d",
            "u" to "d",
            "a" to "c",
            "e" to "c",
            "i" to "v",
            "o" to "v",
            "a" to "v",
            "i" to "z",
            "a" to "z",
            "t" to "y",
            "d" to "y",
            "n" to "y",
            "l" to "y",
            "r" to "y",
            "f" to "y",
            " " to " ",
            "." to " ",
            "," to " ",
            ":" to " ",
            ";" to " ",
            "!" to " ",
            "?" to " ",
            "-" to "-",
            "." to ".",
            "!" to "!",
            "?" to "?",
            "\"" to "\"",
            "(" to ")",
            "=" to "=",
            "=" to ">",
            "-" to ">",
            "/" to "/",
            "*" to "*",
            "#" to "#",
            "_" to "_",
            "0" to "0",
            "1" to "0",
            "1" to "1",
            "1" to "2",
            "2" to "0",
            "2" to "5",
            "th" to "e",
            "in" to "g",
            "io" to "n",
            "er" to "s",
            "en" to "t",
            "an" to "d",
            "es" to "t",
            "at" to "e",
            "al" to "l",
            "it" to "h",
            "te" to "r",
            "re" to "s",
            "co" to "n",
            "co" to "m",
            "pr" to "e",
            "tr" to "y",
            "sh" to "e",
            "wh" to "i",
            "ex" to "t",
            "un" to "t",
            "ab" to "le",
            "ss" to "i",
            "si" to "on",
            "me" to "nt",
            "ne" to "ss",
            "ou" to "l",
            "ea" to "r",
            "ea" to "ch",
            "ar" to "e",
            "re" to "d",
            "an" to "s",
            "to" to "p",
            "st" to "a",
            "is" to "t",
            "or" to "e",
            "le" to "s",
            "de" to "s",
            "li" to "ne",
            "ch" to "a",
            "ic" to "e",
            "be" to "r",
            "the" to "r",
            "the" to "y",
            "th" to "is",
            "th" to "at",
            "wi" to "th",
            "wi" to "ll",
            "oul" to "d",
            "ha" to "ve",
            "fr" to "om",
            "t" to "ing",
            "er" to "ing",
            "ing" to "s",
            "ti" to "on",
            "in" to "gs",
            "at" to "ion",
            "ed" to " ",
            "s" to " ",
            "d" to " ",
            "e" to " ",
            "t" to " ",
            "n" to " ",
            " " to "the",
            " " to "and",
            " " to "to",
            " " to "of",
            " " to "in",
            " " to "is",
            "ment" to "s",
            "ness" to " ",
        )

        private val MERGE_RANK: Map<String, Int> = HashMap<String, Int>().also { map ->
            MERGE_RULES.forEachIndexed { index, rule -> map[rule.first + SEP + rule.second] = index }
        }
    }
}

object TokenizerRegistry {
    const val DEFAULT = "conservative"
    const val BPE = "bpe"

    private val counters = LinkedHashMap<String, TokenCounter>()
    private val modelBindings = LinkedHashMap<String, TokenCounter>()
    private val locks = Any()

    init {
        register(ConservativeTokenCounter())
        register(BpeTokenCounter())
    }

    fun register(counter: TokenCounter) {
        synchronized(locks) { counters[counter.name] = counter }
    }

    fun registerForModel(modelId: String, counter: TokenCounter) {
        synchronized(locks) { modelBindings[modelId] = counter }
    }

    fun unregister(name: String): TokenCounter? = synchronized(locks) { counters.remove(name) }

    fun get(name: String = DEFAULT): TokenCounter = synchronized(locks) {
        counters[name] ?: ConservativeTokenCounter(name)
    }

    fun forModel(modelId: String, fallbackName: String = DEFAULT): TokenCounter = synchronized(locks) {
        modelBindings[modelId] ?: counters[fallbackName] ?: ConservativeTokenCounter(fallbackName)
    }

    fun resetCustomizations() {
        synchronized(locks) {
            counters.clear()
            register(ConservativeTokenCounter())
            register(BpeTokenCounter())
            modelBindings.clear()
        }
    }

    fun known(name: String): Boolean = synchronized(locks) { name in counters }

    fun counterFor(modelId: String, requestedName: String? = null): TokenCounter {
        val explicit = requestedName?.takeIf { it.isNotBlank() } ?: return forModel(modelId, DEFAULT)
        if (known(explicit)) return get(explicit)
        return forModel(modelId, explicit)
    }
}

data class ModelRequest(
    val modelId: String,
    val systemPrompt: String,
    val userPrompt: String,
    val timeoutMs: Long = 15_000,
    val temperature: Double = 0.0,
)

data class ModelResponse(val text: String, val modelId: String)

interface ModelInvoker {
    suspend fun invoke(request: ModelRequest): ModelResponse
}

data class SummaryInput(
    val session: SessionKey,
    val previousSummary: StructuredSummary?,
    val previousCoveredUntil: Long,
    val newMessages: List<MessageRecord>,
    val keepRecentMessages: List<MessageRecord>,
    val taskContext: TaskContextRecord,
    val modelId: String,
)

data class ExtractionInput(
    val session: SessionKey,
    val messages: List<MessageRecord>,
    val existingMemories: List<MemoryRecord>,
    val modelId: String,
)

interface SummaryGenerator {
    suspend fun generate(input: SummaryInput): String?
}

interface MemoryExtractor {
    suspend fun extract(input: ExtractionInput): List<MemoryCandidate>
}

class ExtractionOutputException(message: String) : RuntimeException(message)

enum class ConflictDecision { NO_CONFLICT, CONFIRM, SUPERSEDE, AMBIGUOUS }

interface MemoryConflictResolver {
    suspend fun resolve(existing: MemoryRecord, candidate: MemoryCandidate): ConflictDecision
}

interface MemoryEngine {
    suspend fun appendMessage(session: SessionKey, message: MemoryMessage): MessageRecord
    suspend fun buildContext(request: ContextRequest): ContextResult
    suspend fun retrieve(query: MemoryQuery): List<ScoredMemory>
    suspend fun extractMemories(session: SessionKey, modelId: String = "default"): List<MemoryRecord>
    suspend fun compactContext(session: SessionKey): CompactionResult
    suspend fun updateMemory(record: MemoryRecord): MemoryRecord
    suspend fun deleteMemory(memoryId: String): Boolean

    suspend fun updateTaskContext(session: SessionKey, context: TaskContextRecord): TaskContextRecord
    suspend fun getTaskContext(session: SessionKey): TaskContextRecord?
    suspend fun getMessages(session: SessionKey, afterId: Long = 0, limit: Int = 1000): List<MessageRecord>
    suspend fun getMemories(session: SessionKey, includeGlobal: Boolean = false): List<MemoryRecord>
    suspend fun getSummaryHistory(session: SessionKey): List<SessionSummaryRecord>
    suspend fun close()
}

object SecretGuard {
    private val patterns = listOf(
        Regex("(?i)(api[_-]?key|access[_-]?token|refresh[_-]?token|secret|password|passwd|pwd|authorization|bearer)\\s*[:=：]?\\s*\\S{4,}"),
        Regex("\\b(ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}\\b"),
        Regex("\\bsk-[A-Za-z0-9_-]{16,}\\b"),
        Regex("\\bAKIA[0-9A-Z]{16}\\b"),
        Regex("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{5,}\\b"),
        Regex("(?i)-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        Regex("\\b[0-9]{11}\\b"),
    )

    fun containsSecret(text: String): Boolean = patterns.any { it.containsMatchIn(text) }

    fun redact(text: String): String {
        var out = text
        for (p in patterns) out = p.replace(out, "[REDACTED]")
        return out
    }

    fun forLog(text: String, maxLen: Int = 80): String {
        val cleaned = redact(text).replace(Regex("\\s+"), " ")
        return if (cleaned.length <= maxLen) cleaned else cleaned.take(maxLen) + "…"
    }
}
