package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.InMemoryToolExecutionLedger
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.RunState
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.ToolLedgerEntry
import com.botforge.harness.core.ToolLedgerState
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

private const val SCHED_LEDGER_RUN_ID: String = "run-ledger-recovery"
private const val SCHED_LEDGER_CALL_ID: String = "c1"
private const val SCHED_LEDGER_TOOL_NAME: String = "write_file"
private const val SCHED_LEDGER_NOW: Long = 2_000_000_000L

private class SchedLedgerTaskStore(initial: List<RunRecord>) : TaskStore {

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

private class SchedLedgerHandle(override val runId: String) : RunHandle {

    private val deferred = CompletableDeferred<RunResult>()

    override val job: Job = Job()

    override suspend fun await(): RunResult = deferred.await()
}

private class SchedLedgerRuntime : AgentRuntime {

    val requests: MutableList<RunRequest> = mutableListOf()

    override fun run(request: RunRequest): RunHandle {
        requests.add(request)
        return SchedLedgerHandle(request.runId)
    }

    override suspend fun cancel(runId: String): Boolean = false

    override fun observe(runId: String): Flow<AgentEvent> = emptyFlow()
}

private fun schedLedgerRunningRecord(): RunRecord {
    val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-ledger-recovery")
    return RunRecord(
        runId = SCHED_LEDGER_RUN_ID,
        session = session,
        state = RunState.RUNNING,
        turns = 3,
        lastMessage = "正在写文件",
        pendingToolCalls = emptyList(),
        createdAt = SCHED_LEDGER_NOW - 1_000L,
        updatedAt = SCHED_LEDGER_NOW - 500L,
    )
}

private fun schedLedgerEntry(state: ToolLedgerState): ToolLedgerEntry = ToolLedgerEntry(
    runId = SCHED_LEDGER_RUN_ID,
    callId = SCHED_LEDGER_CALL_ID,
    toolName = SCHED_LEDGER_TOOL_NAME,
    state = state,
    updatedAt = SCHED_LEDGER_NOW,
    resultSummary = null,
)

private fun schedLedgerScheduler(
    ledger: InMemoryToolExecutionLedger,
    runtime: SchedLedgerRuntime,
): DefaultScheduler = DefaultScheduler(
    taskStore = SchedLedgerTaskStore(listOf(schedLedgerRunningRecord())),
    runtimeProvider = { runtime },
    clock = { SCHED_LEDGER_NOW },
    idFactory = { "recovery-message" },
    approvalTimeoutMs = 60_000L,
    toolLedger = ledger,
)

class SchedulerLedgerRecoveryTest {

    @Test
    fun unknownLedgerEntryIsReportedAsUnknownResult() = runBlocking<Unit> {
        val ledger = InMemoryToolExecutionLedger(clock = { SCHED_LEDGER_NOW })
        ledger.record(schedLedgerEntry(ToolLedgerState.UNKNOWN))
        val runtime = SchedLedgerRuntime()
        val report = schedLedgerScheduler(ledger, runtime).recover()
        assertEquals(listOf(SCHED_LEDGER_RUN_ID), report.recovered)
        assertEquals(1, runtime.requests.size)
        val text = runtime.requests[0].input.text
        assertTrue(text.contains("- 工具 $SCHED_LEDGER_TOOL_NAME（调用 ID $SCHED_LEDGER_CALL_ID）：结果未知，禁止自动重跑，需先向用户确认"))
        assertFalse(text.contains("已执行成功，不要重复执行"))
    }

    @Test
    fun succeededLedgerEntryIsReportedAsAlreadyExecuted() = runBlocking<Unit> {
        val ledger = InMemoryToolExecutionLedger(clock = { SCHED_LEDGER_NOW })
        ledger.record(schedLedgerEntry(ToolLedgerState.SUCCEEDED))
        val runtime = SchedLedgerRuntime()
        val report = schedLedgerScheduler(ledger, runtime).recover()
        assertEquals(listOf(SCHED_LEDGER_RUN_ID), report.recovered)
        assertEquals(1, runtime.requests.size)
        val text = runtime.requests[0].input.text
        assertTrue(text.contains("- 工具 $SCHED_LEDGER_TOOL_NAME（调用 ID $SCHED_LEDGER_CALL_ID）：已执行成功，不要重复执行"))
        assertFalse(text.contains("禁止自动重跑"))
    }

    @Test
    fun missingLedgerEntriesKeepPlainContinuationPrompt() = runBlocking<Unit> {
        val ledger = InMemoryToolExecutionLedger(clock = { SCHED_LEDGER_NOW })
        val runtime = SchedLedgerRuntime()
        val report = schedLedgerScheduler(ledger, runtime).recover()
        assertEquals(listOf(SCHED_LEDGER_RUN_ID), report.recovered)
        assertEquals(1, runtime.requests.size)
        val text = runtime.requests[0].input.text
        assertEquals(
            "系统恢复：本任务在进程中断前已执行 3 轮，请基于已有对话历史继续完成原任务。\n" +
                "中断前没有已发出但未完成的工具调用，请直接继续。",
            text,
        )
    }
}
