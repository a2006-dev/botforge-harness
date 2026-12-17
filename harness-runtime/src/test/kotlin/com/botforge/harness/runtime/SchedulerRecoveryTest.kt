package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.RunState
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.ToolCall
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

private const val RECOVERY_APPROVAL_TIMEOUT_MS: Long = 60_000
private const val RECOVERY_NOW: Long = 1_000_000_000L
private const val RECOVERY_RUN_ID: String = "run-awaiting-approval"

private class RecoveryTaskStore(initial: List<RunRecord>) : TaskStore {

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

private class RecoveryHandle(override val runId: String) : RunHandle {

    private val deferred = CompletableDeferred<RunResult>()

    override val job: Job = Job()

    override suspend fun await(): RunResult = deferred.await()
}

private class RecoveryRuntime : AgentRuntime {

    val requests: MutableList<RunRequest> = mutableListOf()

    override fun run(request: RunRequest): RunHandle {
        requests.add(request)
        return RecoveryHandle(request.runId)
    }

    override suspend fun cancel(runId: String): Boolean = false

    override fun observe(runId: String): Flow<AgentEvent> = emptyFlow()
}

private fun awaitingApprovalRecord(): RunRecord {
    val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-recovery")
    return RunRecord(
        runId = RECOVERY_RUN_ID,
        session = session,
        state = RunState.AWAITING_APPROVAL,
        turns = 2,
        lastMessage = "需要审批",
        pendingToolCalls = listOf(ToolCall("c1", "write_file")),
        createdAt = RECOVERY_NOW - RECOVERY_APPROVAL_TIMEOUT_MS * 4,
        updatedAt = RECOVERY_NOW - RECOVERY_APPROVAL_TIMEOUT_MS * 2,
    )
}

class SchedulerApprovalRecoveryTest {

    @Test
    fun expiredApprovalIsResumedAndDroppedFromAwaitingList() = runBlocking<Unit> {
        val store = RecoveryTaskStore(listOf(awaitingApprovalRecord()))
        val runtime = RecoveryRuntime()
        val scheduler = DefaultScheduler(
            taskStore = store,
            runtimeProvider = { runtime },
            clock = { RECOVERY_NOW },
            idFactory = { "recovery-message" },
            approvalTimeoutMs = RECOVERY_APPROVAL_TIMEOUT_MS,
        )
        val report = scheduler.recover()
        assertEquals(listOf(RECOVERY_RUN_ID), report.recovered)
        assertFalse(report.awaitingApproval.contains(RECOVERY_RUN_ID))
        assertTrue(report.skipped.isEmpty())
        assertEquals(1, runtime.requests.size)
        assertEquals(RECOVERY_RUN_ID, runtime.requests[0].runId)
        assertTrue(runtime.requests[0].input.text.contains("审批已超时"))
        assertEquals(RunState.RUNNING, store.get(RECOVERY_RUN_ID)?.state)
    }
}
