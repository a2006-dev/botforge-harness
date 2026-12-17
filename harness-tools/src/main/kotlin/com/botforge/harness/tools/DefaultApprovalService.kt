package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalPolicy
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.rejectReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

class DefaultApprovalService(
    private val defaultTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
) : ApprovalService {

    private val pending = ConcurrentHashMap<String, CompletableDeferred<ApprovalResult>>()
    private val requests = ConcurrentHashMap<String, ApprovalRequest>()

    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult {
        val budget = when {
            timeoutMs > 0 -> timeoutMs
            timeoutMs < 0 -> defaultTimeoutMs
            else -> return ApprovalResult.Timeout
        }
        val gate = CompletableDeferred<ApprovalResult>()
        val existing = pending.putIfAbsent(approval.id, gate)
        if (existing != null) return ApprovalResult.Cancelled
        requests[approval.id] = approval

        return try {
            withTimeoutOrNull(budget) { gate.await() } ?: ApprovalResult.Timeout
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            pending.remove(approval.id, gate)
            requests.remove(approval.id)
        }
    }

    fun pendingRequests(): List<ApprovalRequest> =
        requests.values.sortedBy { it.id }

    fun request(approvalId: String): ApprovalRequest? = requests[approvalId]

    fun complete(approvalId: String, result: ApprovalResult): Boolean {
        val gate = pending[approvalId] ?: return false
        return gate.complete(result)
    }

    fun cancel(approvalId: String): Boolean = complete(approvalId, ApprovalResult.Cancelled)

    fun isPending(approvalId: String): Boolean = pending.containsKey(approvalId)

    companion object {
        const val DEFAULT_APPROVAL_TIMEOUT_MS: Long = 60_000
    }
}

class ApprovalDecider(
    private val policy: (SessionKey) -> ApprovalPolicy = { ApprovalPolicy.ASK },
    private val service: ApprovalService = DefaultApprovalService(),
) {
    suspend fun decide(request: ApprovalRequest, timeoutMs: Long = 60_000): ApprovalResult =
        when (policy(request.session)) {
            ApprovalPolicy.NEVER -> ApprovalResult.Denied
            ApprovalPolicy.ASK -> service.requestApproval(request, timeoutMs)
        }

    fun denialReason(result: ApprovalResult): String? =
        if (result.isApproved) null else result.rejectReason()
}
