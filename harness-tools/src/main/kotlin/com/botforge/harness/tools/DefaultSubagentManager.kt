package com.botforge.harness.tools

import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SubagentEvent
import com.botforge.harness.core.SubagentInfo
import com.botforge.harness.core.SubagentManager
import com.botforge.harness.core.SubagentRequest
import com.botforge.harness.core.SubagentResult
import com.botforge.harness.core.SubagentState
import com.botforge.harness.core.SubagentStopReason
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.subagent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class DefaultSubagentManager(
    private val runtimeFactory: (SubagentRequest, SessionKey, ToolContext) -> AgentRuntime,
    private val limit: Int = DEFAULT_LIMIT,
    private val maxDepth: Int = DEFAULT_MAX_DEPTH,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : SubagentManager {

    internal val records: ConcurrentHashMap<String, Record> = ConcurrentHashMap()
    private val lock = Any()

    override suspend fun spawn(
        request: SubagentRequest,
        parent: SessionKey,
        ctx: ToolContext,
    ): SubagentResult {
        if (depthOf(parent) >= maxDepth) {
            return SubagentResult.Failed("子代理层级已达上限 $maxDepth", SubagentStopReason.ABORTED)
        }
        val handle = idFactory()
        var rejected: SubagentResult? = null
        var record: Record? = null
        synchronized(lock) {
            if (records.values.count { it.state == SubagentState.RUNNING } >= limit) {
                rejected = SubagentResult.Failed("子代理已满 $limit", SubagentStopReason.ABORTED)
            } else {
                val childSession = parent.subagent(handle)
                try {
                    val created = runtimeFactory(request, childSession, ctx)
                    val started = created.run(
                        RunRequest(
                            session = childSession,
                            input = InboundMessage(
                                session = childSession,
                                messageId = handle,
                                text = request.task,
                                sender = ctx.caller,
                            ),
                            runId = handle,
                            systemPrompt = null,
                            maxTurns = request.maxTurns,
                        )
                    )
                    val child = Record(handle, childSession, request.task, clock())
                    child.runtime = created
                    child.runHandle = started
                    records[handle] = child
                    child.events.tryEmit(SubagentEvent.Started(handle, childSession, request.task))
                    child.job = scope.launch { execute(child, started) }
                    record = child
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    rejected = SubagentResult.Failed(error.message ?: "subagent failed", SubagentStopReason.ERROR)
                }
            }
        }
        rejected?.let { return it }
        val started = record ?: return SubagentResult.Failed("subagent failed", SubagentStopReason.ERROR)
        if (request.background) return SubagentResult.Running(handle)
        return started.done.await()
    }

    override fun list(): List<SubagentInfo> = records.values
        .map { it.info() }
        .sortedWith(compareBy<SubagentInfo> { it.startedAt }.thenBy { it.handle })

    override suspend fun cancel(handle: String): Boolean {
        val record = records[handle] ?: return false
        var cancelled = false
        var runtime: AgentRuntime? = null
        var runHandle: RunHandle? = null
        var job: Job? = null
        synchronized(lock) {
            if (record.state == SubagentState.RUNNING) {
                cancelled = terminate(
                    record,
                    SubagentState.CANCELLED,
                    SubagentResult.Failed("子代理已取消", SubagentStopReason.ABORTED),
                )
                runtime = record.runtime
                runHandle = record.runHandle
                job = record.job
            }
        }
        if (!cancelled) return false
        val targetRuntime = runtime
        val targetRun = runHandle
        try {
            if (targetRuntime != null && targetRun != null) {
                targetRuntime.cancel(targetRun.runId)
            }
        } catch (cancelledByCaller: CancellationException) {
            throw cancelledByCaller
        } catch (_: Throwable) {
        } finally {
            job?.cancel()
        }
        return true
    }

    override fun observe(handle: String): Flow<SubagentEvent> = records[handle]?.events ?: emptyFlow()

    fun depthOf(session: SessionKey): Int {
        val marker = "#subagent/"
        var depth = 0
        var cursor = session.chatId
        while (true) {
            val index = cursor.indexOf(marker)
            if (index < 0) return depth
            depth += 1
            cursor = cursor.substring(index + marker.length)
        }
    }

    private suspend fun execute(record: Record, runHandle: RunHandle) {
        try {
            val outcome = mapResult(runHandle.await())
            terminate(record, stateOf(outcome), outcome)
        } catch (cancelled: CancellationException) {
            terminate(
                record,
                SubagentState.CANCELLED,
                SubagentResult.Failed(cancelled.message ?: "子代理已取消", SubagentStopReason.ABORTED),
            )
            throw cancelled
        } catch (error: Throwable) {
            terminate(
                record,
                SubagentState.FAILED,
                SubagentResult.Failed(error.message ?: "subagent failed", SubagentStopReason.ERROR),
            )
        }
    }

    private fun terminate(record: Record, state: SubagentState, result: SubagentResult): Boolean {
        if (!record.finished.compareAndSet(false, true)) return false
        record.state = state
        record.result = result
        record.events.tryEmit(
            SubagentEvent.Finished(record.handle, state, (result as? SubagentResult.Completed)?.output)
        )
        record.done.complete(result)
        return true
    }

    private fun mapResult(result: RunResult): SubagentResult = when (result) {
        is RunResult.Completed -> SubagentResult.Completed(result.finalText)
        is RunResult.Cancelled -> SubagentResult.Failed(result.reason, SubagentStopReason.ABORTED)
        is RunResult.Failed -> SubagentResult.Failed(result.error.message ?: "subagent failed", SubagentStopReason.ERROR)
        is RunResult.RequiresApproval -> SubagentResult.Failed(
            "子代理需要审批 (approval): ${result.approval.toolName}",
            SubagentStopReason.ABORTED,
        )
    }

    private fun stateOf(result: SubagentResult): SubagentState = when (result) {
        is SubagentResult.Completed -> SubagentState.COMPLETED
        is SubagentResult.Failed -> SubagentState.FAILED
        is SubagentResult.Running -> SubagentState.RUNNING
    }

    internal class Record(
        val handle: String,
        val session: SessionKey,
        val task: String,
        val startedAt: Long,
    ) {
        val events: MutableSharedFlow<SubagentEvent> = MutableSharedFlow(extraBufferCapacity = 16)
        val done: CompletableDeferred<SubagentResult> = CompletableDeferred()
        val finished: AtomicBoolean = AtomicBoolean(false)

        @Volatile
        var state: SubagentState = SubagentState.RUNNING

        @Volatile
        var job: Job? = null

        @Volatile
        var runtime: AgentRuntime? = null

        @Volatile
        var runHandle: RunHandle? = null

        @Volatile
        var result: SubagentResult? = null

        fun info(): SubagentInfo = SubagentInfo(
            handle = handle,
            session = session,
            task = task,
            state = state,
            startedAt = startedAt,
        )
    }

    companion object {
        const val DEFAULT_LIMIT: Int = 3
        const val DEFAULT_MAX_DEPTH: Int = 1
    }
}
