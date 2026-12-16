package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.ApprovalPolicy
import com.botforge.harness.core.PlatformRole
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolEffect

class DefaultPolicyEngine(
    private val approvalPolicy: (SessionKey) -> ApprovalPolicy = { ApprovalPolicy.ASK },
) : PolicyEngine {

    override suspend fun check(request: PolicyRequest): PolicyDecision =
        decide(request, approvalPolicy(request.session))

    fun decide(request: PolicyRequest, sessionPolicy: ApprovalPolicy): PolicyDecision {
        val raw = table(
            effect = request.tool.effect,
            tier = request.tool.tier,
            mode = effectiveMode(request.tool.approval),
            owner = request.caller.isOwner,
            manager = isManager(request),
        )
        return when {
            raw == Decision.ASK && sessionPolicy == ApprovalPolicy.NEVER -> PolicyDecision.Deny
            raw == Decision.ASK -> PolicyDecision.Ask(askPrompt(request))
            raw == Decision.DENY -> PolicyDecision.Deny
            else -> PolicyDecision.Allow
        }
    }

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
