package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalRecord
import com.botforge.harness.core.ApprovalState
import com.botforge.harness.core.ApprovalStore
import java.util.concurrent.ConcurrentHashMap

class InMemoryApprovalStore : ApprovalStore {

    private val records = ConcurrentHashMap<String, ApprovalRecord>()
    private val lock = Any()

    private val decided = mutableListOf<Pair<String, ApprovalState>>()

    val decisions: List<Pair<String, ApprovalState>>
        get() = synchronized(lock) { decided.toList() }

    override suspend fun create(record: ApprovalRecord) {
        records[record.approvalId] = record
    }

    override suspend fun get(approvalId: String): ApprovalRecord? = records[approvalId]

    override suspend fun findPending(): List<ApprovalRecord> =
        records.values
            .filter { it.state == ApprovalState.PENDING }
            .sortedWith(compareBy({ it.createdAt }, { it.approvalId }))

    override suspend fun decide(approvalId: String, state: ApprovalState, decidedAt: Long): Boolean =
        synchronized(lock) {
            val current = records[approvalId]
            when {
                current == null -> false
                current.state != ApprovalState.PENDING -> false
                else -> {
                    records[approvalId] = current.copy(state = state, decidedAt = decidedAt)
                    decided.add(approvalId to state)
                    true
                }
            }
        }

    override suspend fun delete(approvalId: String) {
        records.remove(approvalId)
    }
}
