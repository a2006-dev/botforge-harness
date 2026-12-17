package com.botforge.harness.runtime

import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.ApprovalState
import com.botforge.harness.core.ApprovalStore
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.RecoveryReport
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunState
import com.botforge.harness.core.Scheduler
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolExecutionLedger
import com.botforge.harness.core.ToolLedgerEntry
import com.botforge.harness.core.ToolLedgerState
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DefaultScheduler(
    private val taskStore: TaskStore,
    private val runtimeProvider: () -> AgentRuntime,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val approvalTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_APPROVAL_TIMEOUT_MS,
    private val toolLedger: ToolExecutionLedger? = null,
    private val approvalStore: ApprovalStore? = null,
) : Scheduler {

    private val active = ConcurrentHashMap<String, RunHandle>()
    private val claiming: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun recover(): RecoveryReport {
        val recovered = mutableListOf<String>()
        val awaitingApproval = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        var decidedResumed = 0
        val incomplete = taskStore.findIncomplete()
        for (record in incomplete) {
            when (record.state) {
                RunState.RUNNING -> {
                    val entries = lookupLedger(record.runId)
                    val unknown = entries.filter { entry -> entry.state in UNKNOWN_STATES }
                    val succeeded = entries.filter { it.state == ToolLedgerState.SUCCEEDED }
                    val started = start(
                        record = record,
                        ledgerUnknown = unknown,
                        ledgerSucceeded = succeeded,
                    )
                    if (started) recovered.add(record.runId) else skipped.add(record.runId)
                }
                RunState.AWAITING_APPROVAL -> {
                    val expired = approvalExpired(record)
                    val decision = lookupApprovalDecision(record.runId)
                    val decided = decision == ApprovalState.APPROVED || decision == ApprovalState.DENIED
                    val note = when (decision) {
                        ApprovalState.APPROVED -> APPROVAL_GRANTED_NOTE
                        ApprovalState.DENIED -> APPROVAL_DENIED_NOTE
                        ApprovalState.EXPIRED -> APPROVAL_TIMEOUT_NOTE
                        else -> if (expired) APPROVAL_TIMEOUT_NOTE else APPROVAL_PENDING_NOTE
                    }
                    val stillAwaiting = !decided && decision != ApprovalState.EXPIRED && !expired
                    if (start(record, note)) {
                        recovered.add(record.runId)
                        if (decided) decidedResumed += 1
                        if (stillAwaiting) awaitingApproval.add(record.runId)
                    } else {
                        skipped.add(record.runId)
                    }
                }
                else -> skipped.add(record.runId)
            }
        }
        return RecoveryReport(
            recovered = recovered.toList(),
            awaitingApproval = awaitingApproval.toList(),
            skipped = skipped.toList(),
            decidedResumed = decidedResumed,
        )
    }

    override fun schedule(runId: String) {
        if (active.containsKey(runId) || claiming.contains(runId)) return
        scope.launch {
            try {
                val record = taskStore.get(runId) ?: return@launch
                when (record.state) {
                    RunState.RUNNING -> start(record)
                    RunState.AWAITING_APPROVAL -> start(record, approvalResumeNote(record))
                    else -> return@launch
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return@launch
            }
        }
    }

    private suspend fun approvalResumeNote(record: RunRecord): String = when (lookupApprovalDecision(record.runId)) {
        ApprovalState.APPROVED -> APPROVAL_GRANTED_NOTE
        ApprovalState.DENIED -> APPROVAL_DENIED_NOTE
        ApprovalState.EXPIRED -> APPROVAL_TIMEOUT_NOTE
        else -> if (approvalExpired(record)) APPROVAL_TIMEOUT_NOTE else APPROVAL_PENDING_NOTE
    }

    override suspend fun cancelScheduled(runId: String): Boolean {
        active.remove(runId) ?: return false
        runtimeProvider().cancel(runId)
        return true
    }

    private suspend fun start(
        record: RunRecord,
        approvalNote: String? = null,
        ledgerUnknown: List<ToolLedgerEntry> = emptyList(),
        ledgerSucceeded: List<ToolLedgerEntry> = emptyList(),
    ): Boolean {
        if (!claiming.add(record.runId)) return false
        try {
            if (active.containsKey(record.runId)) return false
            val now = clock()
            taskStore.update(record.copy(state = RunState.RUNNING, updatedAt = now))
            val request = buildRequest(record, approvalNote, ledgerUnknown, ledgerSucceeded)
            val handle = runtimeProvider().run(request)
            active[record.runId] = handle
            handle.job.invokeOnCompletion { active.remove(record.runId, handle) }
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return false
        } finally {
            claiming.remove(record.runId)
        }
    }

    private suspend fun lookupLedger(runId: String): List<ToolLedgerEntry> {
        val ledger = toolLedger ?: return emptyList()
        return try {
            ledger.findByRun(runId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            emptyList()
        }
    }

    private suspend fun lookupApprovalDecision(runId: String): ApprovalState? {
        val store = approvalStore ?: return null
        val records = try {
            store.findByRun(runId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return null
        }
        val scoped = records.filter { record -> record.runId == runId }
        if (scoped.any { record -> record.state == ApprovalState.APPROVED }) return ApprovalState.APPROVED
        if (scoped.any { record -> record.state == ApprovalState.DENIED }) return ApprovalState.DENIED
        if (scoped.any { record -> record.state == ApprovalState.EXPIRED }) return ApprovalState.EXPIRED
        if (scoped.any { record -> record.state == ApprovalState.PENDING }) return ApprovalState.PENDING
        return null
    }

    private fun buildRequest(
        record: RunRecord,
        approvalNote: String?,
        ledgerUnknown: List<ToolLedgerEntry>,
        ledgerSucceeded: List<ToolLedgerEntry>,
    ): RunRequest {
        val input = InboundMessage(
            session = record.session,
            messageId = idFactory(),
            text = continuationPrompt(
                record.turns,
                record.pendingToolCalls,
                approvalNote,
                ledgerUnknown,
                ledgerSucceeded,
            ),
            sender = UserIdentity(userId = RECOVERY_USER_ID, displayName = RECOVERY_USER_NAME),
        )
        return RunRequest(
            session = record.session,
            input = input,
            runId = record.runId,
            maxTurns = maxOf(1, DefaultAgentRuntime.DEFAULT_MAX_TURNS - record.turns),
        )
    }

    private fun approvalExpired(record: RunRecord): Boolean =
        clock() - record.updatedAt >= approvalTimeoutMs

    private fun continuationPrompt(
        turns: Int,
        pending: List<ToolCall>,
        approvalNote: String?,
        ledgerUnknown: List<ToolLedgerEntry>,
        ledgerSucceeded: List<ToolLedgerEntry>,
    ): String {
        val header = "系统恢复：本任务在进程中断前已执行 $turns 轮，请基于已有对话历史继续完成原任务。"
        val base = if (approvalNote != null) {
            if (pending.isEmpty()) "$header\n$approvalNote" else "$header\n$approvalNote\n${describePending(pending)}"
        } else if (pending.isEmpty()) {
            "$header\n中断前没有已发出但未完成的工具调用，请直接继续。"
        } else {
            "$header\n${describePending(pending)}\n" +
                "如需这些调用的结果，请自行重新发起：只读且幂等的工具可以安全重试，写操作不要自动重跑，需先向用户确认。"
        }
        val ledgerNote = describeLedger(ledgerUnknown, ledgerSucceeded)
        return if (ledgerNote == null) base else "$base\n$ledgerNote"
    }

    private fun describePending(pending: List<ToolCall>): String {
        val lines = pending.joinToString("\n") { call ->
            "- 工具 ${call.name}（调用 ID ${call.callId}，参数 ${call.arguments}）：结果未知，不能假定已执行成功"
        }
        return "以下工具调用已发出但结果未知：\n$lines"
    }

    private fun describeLedger(
        unknown: List<ToolLedgerEntry>,
        succeeded: List<ToolLedgerEntry>,
    ): String? {
        if (unknown.isEmpty() && succeeded.isEmpty()) return null
        val lines = mutableListOf<String>()
        for (entry in unknown) {
            lines.add("- 工具 ${entry.toolName}（调用 ID ${entry.callId}）：结果未知，禁止自动重跑，需先向用户确认")
        }
        for (entry in succeeded) {
            lines.add("- 工具 ${entry.toolName}（调用 ID ${entry.callId}）：已执行成功，不要重复执行")
        }
        return lines.joinToString("\n")
    }

    companion object {
        const val RECOVERY_USER_ID: String = "harness-scheduler"
        const val RECOVERY_USER_NAME: String = "任务恢复"
        private val UNKNOWN_STATES: Set<ToolLedgerState> =
            setOf(ToolLedgerState.UNKNOWN, ToolLedgerState.EXECUTING, ToolLedgerState.PENDING)
        const val APPROVAL_TIMEOUT_NOTE: String =
            "中断前有一个工具调用在等待用户审批，但审批已超时，按用户拒绝处理：不要重试该调用，也不要假定它已执行，" +
                "请改用其他方式继续完成任务，或向用户说明后结束。"
        const val APPROVAL_PENDING_NOTE: String =
            "中断前有一个工具调用在等待用户审批，审批仍未超时：如需该调用，请原样重新发起，让用户重新审批，" +
                "不要假定它已执行。"
        const val APPROVAL_GRANTED_NOTE: String =
            "中断前有一个工具调用在等待用户审批，用户已批准该调用：可以按原参数直接执行该调用，" +
                "不要再次请求审批，也不要重复执行已经成功的部分。"
        const val APPROVAL_DENIED_NOTE: String =
            "中断前有一个工具调用在等待用户审批，用户已拒绝该调用：不要重试该调用，也不要假定它已执行，" +
                "请改用其他方式继续完成任务，或向用户说明后结束。"
    }
}
