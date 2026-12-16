package com.botforge.harness.runtime

import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.RecoveryReport
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunState
import com.botforge.harness.core.Scheduler
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.ToolCall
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
) : Scheduler {

    private val active = ConcurrentHashMap<String, RunHandle>()
    private val claiming: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun recover(): RecoveryReport {
        val recovered = mutableListOf<String>()
        val awaitingApproval = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val incomplete = taskStore.findIncomplete()
        for (record in incomplete) {
            when (record.state) {
                RunState.RUNNING -> {
                    val started = start(record)
                    if (started) recovered.add(record.runId) else skipped.add(record.runId)
                }
                RunState.AWAITING_APPROVAL -> awaitingApproval.add(record.runId)
                else -> skipped.add(record.runId)
            }
        }
        return RecoveryReport(
            recovered = recovered.toList(),
            awaitingApproval = awaitingApproval.toList(),
            skipped = skipped.toList(),
        )
    }

    override fun schedule(runId: String) {
        if (active.containsKey(runId) || claiming.contains(runId)) return
        scope.launch {
            try {
                val record = taskStore.get(runId) ?: return@launch
                if (record.state != RunState.RUNNING) return@launch
                start(record)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return@launch
            }
        }
    }

    override suspend fun cancelScheduled(runId: String): Boolean {
        active.remove(runId) ?: return false
        runtimeProvider().cancel(runId)
        return true
    }

    private suspend fun start(record: RunRecord): Boolean {
        if (!claiming.add(record.runId)) return false
        try {
            if (active.containsKey(record.runId)) return false
            val now = clock()
            taskStore.update(record.copy(state = RunState.RUNNING, updatedAt = now))
            val handle = runtimeProvider().run(buildRequest(record))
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

    private fun buildRequest(record: RunRecord): RunRequest {
        val input = InboundMessage(
            session = record.session,
            messageId = idFactory(),
            text = continuationPrompt(record.turns, record.pendingToolCalls),
            sender = UserIdentity(userId = RECOVERY_USER_ID, displayName = RECOVERY_USER_NAME),
        )
        return RunRequest(
            session = record.session,
            input = input,
            runId = record.runId,
            maxTurns = maxOf(1, DefaultAgentRuntime.DEFAULT_MAX_TURNS - record.turns),
        )
    }

    private fun continuationPrompt(turns: Int, pending: List<ToolCall>): String {
        val header = "系统恢复：本任务在进程中断前已执行 $turns 轮，请基于已有对话历史继续完成原任务。"
        if (pending.isEmpty()) {
            return "$header\n中断前没有已发出但未完成的工具调用，请直接继续。"
        }
        val lines = pending.joinToString("\n") { call ->
            "- 工具 ${call.name}（调用 ID ${call.callId}，参数 ${call.arguments}）：结果未知，不能假定已执行成功"
        }
        return "$header\n以下工具调用已发出但结果未知：\n$lines\n" +
            "如需这些调用的结果，请自行重新发起：只读且幂等的工具可以安全重试，写操作不要自动重跑，需先向用户确认。"
    }

    companion object {
        const val RECOVERY_USER_ID: String = "harness-scheduler"
        const val RECOVERY_USER_NAME: String = "任务恢复"
    }
}
