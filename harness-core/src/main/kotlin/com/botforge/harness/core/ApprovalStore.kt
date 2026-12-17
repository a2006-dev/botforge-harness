package com.botforge.harness.core

enum class ApprovalState { PENDING, APPROVED, DENIED, EXPIRED }

data class ApprovalRecord(
    val approvalId: String,
    val runId: String,
    val session: SessionKey,
    val toolName: String,
    val prompt: String,
    val state: ApprovalState,
    val createdAt: Long,
    val decidedAt: Long?,
)

interface ApprovalStore {
    suspend fun create(record: ApprovalRecord)
    suspend fun get(approvalId: String): ApprovalRecord?
    suspend fun findPending(): List<ApprovalRecord>
    suspend fun findByRun(runId: String): List<ApprovalRecord> =
        findPending().filter { record -> record.runId == runId }
    suspend fun decide(approvalId: String, state: ApprovalState, decidedAt: Long): Boolean
    suspend fun delete(approvalId: String)
}
