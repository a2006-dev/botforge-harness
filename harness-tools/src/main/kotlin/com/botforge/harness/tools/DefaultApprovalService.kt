package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalPolicy
import com.botforge.harness.core.ApprovalRecord
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ApprovalState
import com.botforge.harness.core.ApprovalStore
import com.botforge.harness.core.SessionApprovalGrants
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.rejectReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

class DefaultApprovalService(
    private val defaultTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
    private val store: ApprovalStore? = null,
    private val grants: SessionApprovalGrants = SessionApprovalGrants.shared,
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
            persistCreate(approval)
            val outcome = withTimeoutOrNull(budget) { gate.await() } ?: ApprovalResult.Timeout
            persistDecision(approval.id, outcome)
            recordGrant(approval, outcome)
            outcome
        } finally {
            pending.remove(approval.id, gate)
            requests.remove(approval.id)
        }
    }

    suspend fun expirePending(): Int {
        val target = store ?: return 0
        val now = System.currentTimeMillis()
        var expired = 0
        val records = try {
            target.findPending()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return 0
        }
        for (record in records) {
            if (pending.containsKey(record.approvalId)) continue
            val applied = try {
                target.decide(record.approvalId, ApprovalState.EXPIRED, now)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (applied) expired += 1
        }
        return expired
    }

    fun pendingRequests(): List<ApprovalRequest> =
        requests.values.sortedBy { it.id }

    fun request(approvalId: String): ApprovalRequest? = requests[approvalId]

    fun complete(approvalId: String, result: ApprovalResult): Boolean {
        val gate = pending[approvalId] ?: return false
        return gate.complete(result)
    }

    fun allowOnce(approvalId: String): Boolean = complete(approvalId, ApprovalResult.AllowedOnce)

    private fun recordGrant(approval: ApprovalRequest, outcome: ApprovalResult) {
        if (outcome != ApprovalResult.AllowedOnce) return
        grants.grant(approval.session, approval.toolName)
    }

    fun cancel(approvalId: String): Boolean = complete(approvalId, ApprovalResult.Cancelled)

    fun isPending(approvalId: String): Boolean = pending.containsKey(approvalId)

    private suspend fun persistCreate(approval: ApprovalRequest) {
        val target = store ?: return
        val record = ApprovalRecord(
            approvalId = approval.id,
            runId = approval.runId,
            session = approval.session,
            toolName = approval.toolName,
            prompt = approval.prompt,
            state = ApprovalState.PENDING,
            createdAt = System.currentTimeMillis(),
            decidedAt = null,
        )
        try {
            target.create(record)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Unit
        }
    }

    private suspend fun persistDecision(approvalId: String, result: ApprovalResult) {
        val target = store ?: return
        try {
            target.decide(approvalId, result.toApprovalState(), System.currentTimeMillis())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Unit
        }
    }

    private fun ApprovalResult.toApprovalState(): ApprovalState = when (this) {
        ApprovalResult.Allowed, ApprovalResult.AllowedOnce -> ApprovalState.APPROVED
        ApprovalResult.Timeout -> ApprovalState.EXPIRED
        ApprovalResult.Denied, ApprovalResult.Cancelled, ApprovalResult.Unavailable -> ApprovalState.DENIED
    }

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
