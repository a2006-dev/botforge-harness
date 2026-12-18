package com.botforge.harness.runtime

import com.botforge.harness.core.ContextManager
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.ContextStatus
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.SessionKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ContextOutcome(
    val result: ContextResult,
    val accepted: Boolean,
    val rebuildSystemPrompt: Boolean,
    val remeasureTokens: Boolean,
    val rejectionReason: String? = null,
)

class DefaultContextManager(
    private val memoryAdapter: MemoryAdapter,
) : ContextManager {

    private val lock = Mutex()
    private val rebuildRequired = LinkedHashMap<SessionKey, Boolean>()

    override suspend fun buildContext(request: ContextRequest): ContextResult =
        memoryAdapter.buildContext(request.session, request)

    suspend fun build(request: ContextRequest): ContextOutcome = lock.withLock {
        val result = memoryAdapter.buildContext(request.session, request)
        val applied = result.compactionApplied
        val insufficient = result.status == ContextStatus.BUDGET_INSUFFICIENT
        if (applied) {
            rebuildRequired[request.session] = true
        }
        ContextOutcome(
            result = result,
            accepted = !insufficient,
            rebuildSystemPrompt = applied,
            remeasureTokens = applied || result.compactionTriggered || insufficient,
            rejectionReason = if (insufficient) budgetRejection(result) else null,
        )
    }

    suspend fun consumeRebuildRequired(session: SessionKey): Boolean = lock.withLock {
        rebuildRequired.remove(session) ?: false
    }

    fun rebuildRequired(session: SessionKey): Boolean = rebuildRequired[session] == true

    private fun budgetRejection(result: ContextResult): String {
        val percent = (result.contextUsage * 100).toInt()
        return "上下文预算不足，本次请求被拒绝（当前用量约 $percent%）"
    }
}
