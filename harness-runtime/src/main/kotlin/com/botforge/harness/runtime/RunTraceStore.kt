package com.botforge.harness.runtime

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

data class RunTraceEntry(
    val runId: String,
    val sessionId: String,
    val modelId: String,
    val queueMs: Long,
    val memoryRetrievalMs: Long,
    val modelMs: Long,
    val toolMs: Long,
    val totalMs: Long,
    val inputTokens: Int,
    val outputTokens: Int,
    val estimatedCostUsd: Double,
    val finalStatus: String,
    val ttftMs: Long = 0L,
    val promptChars: Int = 0,
)

interface RunTraceSink {
    fun record(entry: RunTraceEntry)
}

class JsonlTraceStore(private val file: Path) : RunTraceSink {

    override fun record(entry: RunTraceEntry) {
        runCatching {
            val parent = file.parent
            if (parent != null) Files.createDirectories(parent)
            File(file.toString()).appendText(encodeLine(entry) + "\n", Charsets.UTF_8)
        }
    }

    private fun encodeLine(entry: RunTraceEntry): String = JsonObject(
        mapOf(
            "runId" to JsonPrimitive(entry.runId),
            "sessionId" to JsonPrimitive(entry.sessionId),
            "modelId" to JsonPrimitive(entry.modelId),
            "queueMs" to JsonPrimitive(entry.queueMs),
            "memoryRetrievalMs" to JsonPrimitive(entry.memoryRetrievalMs),
            "modelMs" to JsonPrimitive(entry.modelMs),
            "toolMs" to JsonPrimitive(entry.toolMs),
            "totalMs" to JsonPrimitive(entry.totalMs),
            "inputTokens" to JsonPrimitive(entry.inputTokens),
            "outputTokens" to JsonPrimitive(entry.outputTokens),
            "estimatedCostUsd" to JsonPrimitive(entry.estimatedCostUsd),
            "finalStatus" to JsonPrimitive(entry.finalStatus),
            "ttftMs" to JsonPrimitive(entry.ttftMs),
            "promptChars" to JsonPrimitive(entry.promptChars),
        )
    ).toString()
}
