package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalRecord
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalState
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.SessionKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DefaultApprovalServicePersistenceTest {

    private val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")

    private fun approval(id: String) = ApprovalRequest(
        id = id,
        session = session,
        prompt = "允许吗？",
        toolName = "probe",
        runId = "run-1",
    )

    private suspend fun awaitPendingRecord(store: InMemoryApprovalStore, approvalId: String): ApprovalRecord {
        repeat(POLL_LIMIT) {
            val record = store.get(approvalId)
            if (record != null && record.state == ApprovalState.PENDING) return record
            yield()
        }
        return assertNotNull(store.get(approvalId), "approval record was never persisted")
    }

    private suspend fun awaitState(store: InMemoryApprovalStore, approvalId: String): ApprovalState {
        repeat(POLL_LIMIT) {
            val state = store.get(approvalId)?.state
            if (state != null && state != ApprovalState.PENDING) return state
            yield()
        }
        return store.get(approvalId)?.state ?: error("approval record disappeared")
    }

    @Test
    fun pendingApprovalIsPersistedAndDecisionIsRecorded() = runBlocking<Unit> {
        val store = InMemoryApprovalStore()
        val service = DefaultApprovalService(APPROVAL_TIMEOUT_MS, store)
        val awaiting: Job = launch(start = CoroutineStart.UNDISPATCHED) {
            service.requestApproval(approval(APPROVAL_ID), APPROVAL_TIMEOUT_MS)
        }
        val persisted = awaitPendingRecord(store, APPROVAL_ID)
        assertEquals(ApprovalState.PENDING, persisted.state)
        assertEquals("run-1", persisted.runId)
        assertEquals("probe", persisted.toolName)

        assertTrue(service.complete(APPROVAL_ID, ApprovalResult.AllowedOnce))
        awaiting.join()
        assertEquals(ApprovalState.APPROVED, awaitState(store, APPROVAL_ID))
        assertEquals(listOf(APPROVAL_ID to ApprovalState.APPROVED), store.decisions)
        assertNotNull(store.get(APPROVAL_ID)?.decidedAt)
        assertTrue(store.findPending().isEmpty())
        assertFalse(service.isPending(APPROVAL_ID))
        assertTrue(service.pendingRequests().isEmpty())
    }

    @Test
    fun expirePendingClosesOrphanedRecordsFromAPreviousProcess() = runBlocking<Unit> {
        val store = InMemoryApprovalStore()
        store.create(
            ApprovalRecord(
                approvalId = ORPHAN_ID,
                runId = "run-orphan",
                session = session,
                toolName = "probe",
                prompt = "允许吗？",
                state = ApprovalState.PENDING,
                createdAt = 1L,
                decidedAt = null,
            ),
        )
        val service = DefaultApprovalService(APPROVAL_TIMEOUT_MS, store)
        assertEquals(1, service.expirePending())
        assertEquals(ApprovalState.EXPIRED, store.get(ORPHAN_ID)?.state)
        assertTrue(store.findPending().isEmpty())
        assertEquals(0, service.expirePending())
    }

    @Test
    fun storeFailuresDoNotBreakApprovalFlow() = runBlocking<Unit> {
        val failing = object : com.botforge.harness.core.ApprovalStore {
            override suspend fun create(record: ApprovalRecord) {
                throw IllegalStateException("disk full")
            }

            override suspend fun get(approvalId: String): ApprovalRecord? = null

            override suspend fun findPending(): List<ApprovalRecord> = emptyList()

            override suspend fun decide(approvalId: String, state: ApprovalState, decidedAt: Long): Boolean {
                throw IllegalStateException("disk full")
            }

            override suspend fun delete(approvalId: String) {
                throw IllegalStateException("disk full")
            }
        }
        val service = DefaultApprovalService(APPROVAL_TIMEOUT_MS, failing)
        val awaiting: Job = launch(start = CoroutineStart.UNDISPATCHED) {
            service.requestApproval(approval(APPROVAL_ID), APPROVAL_TIMEOUT_MS)
        }
        assertTrue(service.isPending(APPROVAL_ID))
        assertTrue(service.complete(APPROVAL_ID, ApprovalResult.Allowed))
        awaiting.join()
        assertFalse(service.isPending(APPROVAL_ID))
        assertEquals(0, service.expirePending())
    }

    companion object {
        private const val APPROVAL_ID = "approval-persist-1"
        private const val ORPHAN_ID = "approval-persist-orphan"
        private const val APPROVAL_TIMEOUT_MS = 10_000L
        private const val POLL_LIMIT = 200
    }
}
