package com.botforge.harness.core

enum class ToolLedgerState { PENDING, EXECUTING, SUCCEEDED, FAILED, DENIED, UNKNOWN }

data class ToolLedgerEntry(
    val runId: String,
    val callId: String,
    val toolName: String,
    val state: ToolLedgerState,
    val updatedAt: Long,
    val resultSummary: String? = null,
    val argsHash: String = "",
    val idempotencyKey: String = "",
)

interface ToolExecutionLedger {
    suspend fun record(entry: ToolLedgerEntry)
    suspend fun findByRun(runId: String): List<ToolLedgerEntry>
    suspend fun findByCall(runId: String, callId: String): ToolLedgerEntry?
    suspend fun markStaleAsUnknown(): Int
}
