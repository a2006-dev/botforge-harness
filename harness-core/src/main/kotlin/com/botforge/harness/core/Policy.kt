package com.botforge.harness.core

interface PolicyEngine {
    suspend fun check(request: PolicyRequest): PolicyDecision
}

data class PolicyRequest(
    val tool: ToolSpec,
    val call: ToolCall,
    val caller: UserIdentity,
    val session: SessionKey,
)

sealed interface PolicyDecision {
    data object Allow : PolicyDecision
    data object Deny : PolicyDecision
    data class Ask(val prompt: String) : PolicyDecision
}

enum class ApprovalPolicy { ASK, NEVER }

data class ApprovalRequest(
    val id: String,
    val session: SessionKey,
    val prompt: String,
    val toolName: String,
    val runId: String = "",
)

sealed interface ApprovalResult {
    data object Allowed : ApprovalResult
    data object AllowedOnce : ApprovalResult
    data object Denied : ApprovalResult
    data object Cancelled : ApprovalResult
    data object Unavailable : ApprovalResult
    data object Timeout : ApprovalResult

    val isApproved: Boolean get() = this is Allowed || this is AllowedOnce
}

interface ApprovalService {
    suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long = 60_000): ApprovalResult
}

fun ApprovalResult.rejectReason(): String = when (this) {
    ApprovalResult.Denied -> "用户拒绝"
    ApprovalResult.Cancelled -> "审批已撤回"
    ApprovalResult.Unavailable -> "当前会话无法审批"
    ApprovalResult.Timeout -> "审批超时"
    ApprovalResult.Allowed, ApprovalResult.AllowedOnce -> "已允许"
}
