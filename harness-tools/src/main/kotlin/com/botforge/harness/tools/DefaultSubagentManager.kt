package com.botforge.harness.tools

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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class DefaultSubagentManager(
    private val limit: Int = DEFAULT_LIMIT,
    private val maxDepth: Int = DEFAULT_MAX_DEPTH,
) : SubagentManager {

    private val active = ConcurrentHashMap<String, SubagentInfo>()
    private val sequence = AtomicInteger(0)

    override suspend fun spawn(
        request: SubagentRequest,
        parent: SessionKey,
        ctx: ToolContext,
    ): SubagentResult {
        if (depthOf(parent) >= maxDepth) {
            return SubagentResult.Failed("子代理层级已达上限 $maxDepth", SubagentStopReason.ABORTED)
        }
        if (active.size >= limit) {
            return SubagentResult.Failed("子代理已满 ${active.size}/$limit", SubagentStopReason.ABORTED)
        }
        val handle = "sa-${sequence.incrementAndGet()}"
        active[handle] = SubagentInfo(
            handle = handle,
            session = parent.subagent(handle),
            task = request.task,
            state = SubagentState.RUNNING,
            startedAt = System.currentTimeMillis(),
        )
        return SubagentResult.Running(handle)
    }

    override fun list(): List<SubagentInfo> = active.values.sortedBy { it.startedAt }

    override suspend fun cancel(handle: String): Boolean {
        val info = active[handle] ?: return false
        if (info.state != SubagentState.RUNNING) return false
        active[handle] = info.copy(state = SubagentState.CANCELLED)
        return true
    }

    override fun observe(handle: String): Flow<SubagentEvent> = emptyFlow()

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

    companion object {
        const val DEFAULT_LIMIT: Int = 3
        const val DEFAULT_MAX_DEPTH: Int = 1
    }
}
