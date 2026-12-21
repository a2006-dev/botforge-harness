package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.ApprovalPolicy
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.PlatformRole
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.RiskTier
import com.botforge.harness.core.SessionApprovalGrants
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolEffect

class DefaultPolicyEngine(
    private val approvalPolicy: (SessionKey) -> ApprovalPolicy,
    private val grants: SessionApprovalGrants,
) : PolicyEngine {

    constructor(approvalPolicy: (SessionKey) -> ApprovalPolicy) :
        this(approvalPolicy, SessionApprovalGrants.shared)

    constructor(grants: SessionApprovalGrants) :
        this({ ApprovalPolicy.ASK }, grants)

    constructor() : this({ ApprovalPolicy.ASK }, SessionApprovalGrants.shared)

    override suspend fun check(request: PolicyRequest): PolicyDecision =
        decide(request, approvalPolicy(request.session))

    fun decide(request: PolicyRequest, sessionPolicy: ApprovalPolicy): PolicyDecision {
        val raw = applyRiskTier(
            base = table(
                effect = request.tool.effect,
                tier = request.tool.tier,
                mode = effectiveMode(request.tool.approval),
                owner = request.caller.isOwner,
                manager = isManager(request),
            ),
            request = request,
        )
        return when {
            raw == Decision.ASK && sessionPolicy == ApprovalPolicy.NEVER -> PolicyDecision.Deny
            raw == Decision.ASK -> PolicyDecision.Ask(askPrompt(request))
            raw == Decision.DENY -> PolicyDecision.Deny
            else -> PolicyDecision.Allow
        }
    }

    fun applyRiskTier(base: Decision, request: PolicyRequest): Decision {
        if (request.tool.tier != PrivilegeTier.NORMAL) return base
        if (base == Decision.DENY) return base
        val granted = grants.isGranted(request.session, request.tool.name)
        return when (request.tool.riskTier) {
            RiskTier.READ_ONLY -> base
            RiskTier.REVERSIBLE_WRITE -> if (granted) Decision.ALLOW else Decision.ASK
            RiskTier.DESTRUCTIVE_OR_EXTERNAL -> if (granted) Decision.ALLOW else Decision.ASK
        }
    }

    fun recordApprovalResult(session: SessionKey, toolName: String, result: ApprovalResult) {
        if (result == ApprovalResult.AllowedOnce) grants.grant(session, toolName)
    }

    fun revokeSessionGrants(session: SessionKey) {
        grants.revoke(session)
    }

    fun isGranted(session: SessionKey, toolName: String): Boolean = grants.isGranted(session, toolName)

    fun table(
        effect: ToolEffect,
        tier: PrivilegeTier,
        mode: ApprovalMode,
        owner: Boolean,
        manager: Boolean,
    ): Decision = when {
        tier != PrivilegeTier.NORMAL -> if (owner) Decision.ASK else Decision.DENY
        effect == ToolEffect.READ && owner -> Decision.ALLOW
        effect == ToolEffect.READ && manager -> Decision.ALLOW
        effect == ToolEffect.READ && mode == ApprovalMode.EVERYONE -> Decision.ALLOW
        effect == ToolEffect.READ -> Decision.DENY
        effect == ToolEffect.WRITE && owner -> Decision.ASK
        effect == ToolEffect.WRITE && manager && mode == ApprovalMode.EVERYONE -> Decision.ALLOW
        effect == ToolEffect.WRITE && manager -> Decision.ASK
        else -> Decision.DENY
    }

    fun effectiveMode(mode: ApprovalMode): ApprovalMode =
        if (mode == ApprovalMode.INHERIT) ApprovalMode.ADMIN else mode

    fun isManager(request: PolicyRequest): Boolean =
        request.caller.isOwner ||
            PlatformRole.OWNER in request.caller.roles ||
            PlatformRole.ADMIN in request.caller.roles

    fun askPrompt(request: PolicyRequest): String {
        val who = request.caller.displayName ?: request.caller.userId
        return "是否允许 $who 使用工具 ${request.tool.name}？"
    }

    enum class Decision { ALLOW, ASK, DENY }
}
