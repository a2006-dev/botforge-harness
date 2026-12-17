package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.ApprovalRecord
import com.botforge.harness.core.ApprovalState
import com.botforge.harness.core.ApprovalStore
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.RunState
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.TaskStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val APPROVAL_RECOVERY_RUN_ID: String = "run-approval-decision"
private const val APPROVAL_RECOVERY_NOW: Long = 3_000_000_000L
private const val APPROVAL_RECOVERY_TIMEOUT_MS: Long = 60_000L
private const val APPROVAL_RECOVERY_ID: String = "approval-decision-1"
private const val APPROVAL_RECOVERY_TOOL_NAME: String = "write_file"
private const val APPROVAL_GRANTED_MARKER: String = "用户已批准该调用"
private const val APPROVAL_DENIED_MARKER: String = "用户已拒绝该调用"

private class ApprovalDecisionTaskStore(initial: List<RunRecord>) : TaskStore {

    private val records = ConcurrentHashMap<String, RunRecord>()

    init {
        initial.forEach { records[it.runId] = it }
    }

    override suspend fun create(run: RunRecord) {
        records[run.runId] = run
    }

    override suspend fun update(run: RunRecord) {
        records[run.runId] = run
    }

    override suspend fun get(runId: String): RunRecord? = records[runId]

    override suspend fun findIncomplete(): List<RunRecord> = records.values.filter {
        it.state == RunState.RUNNING || it.state == RunState.AWAITING_APPROVAL
    }

    override suspend fun delete(runId: String) {
        records.remove(runId)
    }
}

private class ApprovalDecisionHandle(override val runId: String) : RunHandle {

    private val deferred = CompletableDeferred<RunResult>()

    override val job: Job = Job()

    override suspend fun await(): RunResult = deferred.await()
}

private class ApprovalDecisionRuntime : AgentRuntime {

    val requests: MutableList<RunRequest> = mutableListOf()

    override fun run(request: RunRequest): RunHandle {
        requests.add(request)
        return ApprovalDecisionHandle(request.runId)
    }

    override suspend fun cancel(runId: String): Boolean = false

    override fun observe(runId: String): Flow<AgentEvent> = emptyFlow()
}

private class FakeApprovalStore(initial: List<ApprovalRecord>) : ApprovalStore {

    private val records = ConcurrentHashMap<String, ApprovalRecord>()

    init {
        initial.forEach { records[it.approvalId] = it }
    }

    override suspend fun create(record: ApprovalRecord) {
        records[record.approvalId] = record
    }

    override suspend fun get(approvalId: String): ApprovalRecord? = records[approvalId]

    override suspend fun findPending(): List<ApprovalRecord> =
        records.values
            .filter { it.state == ApprovalState.PENDING }
            .sortedWith(compareBy<ApprovalRecord>({ it.createdAt }, { it.approvalId }))

    override suspend fun findByRun(runId: String): List<ApprovalRecord> =
        records.values
            .filter { it.runId == runId }
            .sortedWith(compareBy<ApprovalRecord>({ it.createdAt }, { it.approvalId }))

    override suspend fun decide(approvalId: String, state: ApprovalState, decidedAt: Long): Boolean {
        val existing = records[approvalId] ?: return false
        if (existing.state != ApprovalState.PENDING) return false
        records[approvalId] = existing.copy(state = state, decidedAt = decidedAt)
        return true
    }

    override suspend fun delete(approvalId: String) {
        records.remove(approvalId)
    }
}

private class FailingApprovalStore : ApprovalStore {

    override suspend fun create(record: ApprovalRecord) {
        throw IllegalStateException("approval store offline")
    }

    override suspend fun get(approvalId: String): ApprovalRecord? {
        throw IllegalStateException("approval store offline")
    }

    override suspend fun findPending(): List<ApprovalRecord> {
        throw IllegalStateException("approval store offline")
    }

    override suspend fun findByRun(runId: String): List<ApprovalRecord> {
        throw IllegalStateException("approval store offline")
    }

    override suspend fun decide(approvalId: String, state: ApprovalState, decidedAt: Long): Boolean {
        throw IllegalStateException("approval store offline")
    }

    override suspend fun delete(approvalId: String) {
        throw IllegalStateException("approval store offline")
    }
}

private fun approvalRecoverySession(): SessionKey =
    SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-approval-decision")

private fun approvalRecoveryAwaitingRecord(): RunRecord = RunRecord(
    runId = APPROVAL_RECOVERY_RUN_ID,
    session = approvalRecoverySession(),
    state = RunState.AWAITING_APPROVAL,
    turns = 2,
    lastMessage = "等待审批",
    pendingToolCalls = emptyList(),
    createdAt = APPROVAL_RECOVERY_NOW - APPROVAL_RECOVERY_TIMEOUT_MS * 4,
    updatedAt = APPROVAL_RECOVERY_NOW - APPROVAL_RECOVERY_TIMEOUT_MS * 2,
)

private fun approvalRecoveryFreshRecord(): RunRecord =
    approvalRecoveryAwaitingRecord().copy(updatedAt = APPROVAL_RECOVERY_NOW - 1_000L)

private fun approvalRecoveryRecord(state: ApprovalState, runId: String): ApprovalRecord = ApprovalRecord(
    approvalId = APPROVAL_RECOVERY_ID,
    runId = runId,
    session = approvalRecoverySession(),
    toolName = APPROVAL_RECOVERY_TOOL_NAME,
    prompt = "允许写入文件？",
    state = state,
    createdAt = APPROVAL_RECOVERY_NOW - APPROVAL_RECOVERY_TIMEOUT_MS * 3,
    decidedAt = if (state == ApprovalState.PENDING) null else APPROVAL_RECOVERY_NOW - APPROVAL_RECOVERY_TIMEOUT_MS,
)

private fun approvalDecisionScheduler(
    record: RunRecord,
    runtime: ApprovalDecisionRuntime,
    store: ApprovalStore?,
): DefaultScheduler = DefaultScheduler(
    taskStore = ApprovalDecisionTaskStore(listOf(record)),
    runtimeProvider = { runtime },
    clock = { APPROVAL_RECOVERY_NOW },
    idFactory = { "recovery-message" },
    approvalTimeoutMs = APPROVAL_RECOVERY_TIMEOUT_MS,
    approvalStore = store,
)

class SchedulerApprovalRecoveryTest {

    @Test
    fun approvedDecisionFromPreviousProcessIsHonoured() = runBlocking<Unit> {
        val store = FakeApprovalStore(listOf(approvalRecoveryRecord(ApprovalState.APPROVED, APPROVAL_RECOVERY_RUN_ID)))
        val runtime = ApprovalDecisionRuntime()
        val report = approvalDecisionScheduler(approvalRecoveryAwaitingRecord(), runtime, store).recover()
        assertEquals(listOf(APPROVAL_RECOVERY_RUN_ID), report.recovered)
        assertEquals(1, report.decidedResumed)
        assertFalse(report.awaitingApproval.contains(APPROVAL_RECOVERY_RUN_ID))
        assertTrue(report.skipped.isEmpty())
        assertEquals(1, runtime.requests.size)
        val text = runtime.requests[0].input.text
        assertTrue(text.contains(APPROVAL_GRANTED_MARKER))
        assertFalse(text.contains(APPROVAL_DENIED_MARKER))
    }

    @Test
    fun deniedDecisionFromPreviousProcessIsHonoured() = runBlocking<Unit> {
        val store = FakeApprovalStore(listOf(approvalRecoveryRecord(ApprovalState.DENIED, APPROVAL_RECOVERY_RUN_ID)))
        val runtime = ApprovalDecisionRuntime()
        val report = approvalDecisionScheduler(approvalRecoveryAwaitingRecord(), runtime, store).recover()
        assertEquals(listOf(APPROVAL_RECOVERY_RUN_ID), report.recovered)
        assertEquals(1, report.decidedResumed)
        assertFalse(report.awaitingApproval.contains(APPROVAL_RECOVERY_RUN_ID))
        assertEquals(1, runtime.requests.size)
        val text = runtime.requests[0].input.text
        assertTrue(text.contains(APPROVAL_DENIED_MARKER))
        assertFalse(text.contains(APPROVAL_GRANTED_MARKER))
    }

    @Test
    fun recordOfAnotherRunIsIgnored() = runBlocking<Unit> {
        val store = FakeApprovalStore(listOf(approvalRecoveryRecord(ApprovalState.APPROVED, "other-run")))
        val runtime = ApprovalDecisionRuntime()
        val report = approvalDecisionScheduler(approvalRecoveryAwaitingRecord(), runtime, store).recover()
        assertEquals(listOf(APPROVAL_RECOVERY_RUN_ID), report.recovered)
        assertEquals(0, report.decidedResumed)
        val text = runtime.requests[0].input.text
        assertTrue(text.contains("审批已超时"))
        assertFalse(text.contains(APPROVAL_GRANTED_MARKER))
    }

    @Test
    fun missingStoreKeepsPendingNoteForFreshRecord() = runBlocking<Unit> {
        val runtime = ApprovalDecisionRuntime()
        val report = approvalDecisionScheduler(approvalRecoveryFreshRecord(), runtime, null).recover()
        assertEquals(listOf(APPROVAL_RECOVERY_RUN_ID), report.recovered)
        assertEquals(0, report.decidedResumed)
        assertTrue(report.awaitingApproval.contains(APPROVAL_RECOVERY_RUN_ID))
        val text = runtime.requests[0].input.text
        assertTrue(text.contains("审批仍未超时"))
        assertFalse(text.contains(APPROVAL_GRANTED_MARKER))
        assertFalse(text.contains(APPROVAL_DENIED_MARKER))
    }

    @Test
    fun pendingRecordKeepsTimeoutNoteForExpiredRun() = runBlocking<Unit> {
        val store = FakeApprovalStore(listOf(approvalRecoveryRecord(ApprovalState.PENDING, APPROVAL_RECOVERY_RUN_ID)))
        val runtime = ApprovalDecisionRuntime()
        val report = approvalDecisionScheduler(approvalRecoveryAwaitingRecord(), runtime, store).recover()
        assertEquals(listOf(APPROVAL_RECOVERY_RUN_ID), report.recovered)
        assertEquals(0, report.decidedResumed)
        assertFalse(report.awaitingApproval.contains(APPROVAL_RECOVERY_RUN_ID))
        assertTrue(runtime.requests[0].input.text.contains("审批已超时"))
    }

    @Test
    fun failingStoreFallsBackToExistingBehaviour() = runBlocking<Unit> {
        val runtime = ApprovalDecisionRuntime()
        val report = approvalDecisionScheduler(approvalRecoveryAwaitingRecord(), runtime, FailingApprovalStore()).recover()
        assertEquals(listOf(APPROVAL_RECOVERY_RUN_ID), report.recovered)
        assertEquals(0, report.decidedResumed)
        assertTrue(report.skipped.isEmpty())
        assertEquals(1, runtime.requests.size)
        assertTrue(runtime.requests[0].input.text.contains("审批已超时"))
    }
}
