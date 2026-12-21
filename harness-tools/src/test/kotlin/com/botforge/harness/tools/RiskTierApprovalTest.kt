package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.RiskTier
import com.botforge.harness.core.SessionApprovalGrants
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RiskTierApprovalTest {

    private val grants = SessionApprovalGrants()
    private val engine = DefaultPolicyEngine(grants)
    private val service = DefaultApprovalService(grants = grants)
    private val owner = UserIdentity("owner", "Owner", isOwner = true)
    private val member = UserIdentity("member", "Member")
    private val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-risk")
    private val prompt = "是否允许 Owner 使用工具 danger？"

    private fun request(
        toolName: String = "danger",
        effect: ToolEffect = ToolEffect.WRITE,
        riskTier: RiskTier = RiskTier.READ_ONLY,
        caller: UserIdentity = owner,
    ) = PolicyRequest(
        tool = ToolSpec(
            name = toolName,
            description = "probe",
            parameters = JsonSchema.empty,
            effect = effect,
            riskTier = riskTier,
        ),
        call = ToolCall(callId = "call-1", name = toolName),
        caller = caller,
        session = session,
    )

    @Test
    fun destructiveToolAlwaysAsksBeforeAnyGrant() = runBlocking<Unit> {
        val req = request(riskTier = RiskTier.DESTRUCTIVE_OR_EXTERNAL)
        assertEquals(PolicyDecision.Ask(prompt), engine.check(req))
        assertFalse(grants.isGranted(session, "danger"))
    }

    @Test
    fun reversibleWriteAsksOnlyWhenNotSessionApproved() = runBlocking<Unit> {
        val req = request(toolName = "edit", riskTier = RiskTier.REVERSIBLE_WRITE)
        assertEquals(PolicyDecision.Ask("是否允许 Owner 使用工具 edit？"), engine.check(req))
        grants.grant(session, "edit")
        assertEquals(PolicyDecision.Allow, engine.check(req))
    }

    @Test
    fun readOnlyToolIsAllowedWithoutApproval() = runBlocking<Unit> {
        val req = request(toolName = "peek", effect = ToolEffect.READ, riskTier = RiskTier.READ_ONLY)
        assertEquals(PolicyDecision.Allow, engine.check(req))
    }

    @Test
    fun allowedOnceApprovalMakesDestructiveToolAllowedInSameSession() = runBlocking<Unit> {
        val req = request(riskTier = RiskTier.DESTRUCTIVE_OR_EXTERNAL)
        assertEquals(PolicyDecision.Ask(prompt), engine.check(req))

        val approval = ApprovalRequest(
            id = "a1",
            session = session,
            prompt = prompt,
            toolName = "danger",
            runId = "run-1",
        )
        var outcome: ApprovalResult? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome = service.requestApproval(approval, 5_000)
        }
        var attempts = 0
        while (!service.isPending(approval.id) && attempts < 200) {
            yield()
            attempts += 1
        }
        assertTrue(service.isPending(approval.id))
        assertTrue(service.allowOnce(approval.id))
        job.join()

        assertEquals(ApprovalResult.AllowedOnce, outcome)
        assertEquals(PolicyDecision.Allow, engine.check(req))
        assertTrue(grants.isGranted(session, "danger"))

        val otherSession = request(riskTier = RiskTier.DESTRUCTIVE_OR_EXTERNAL).copy(
            session = session.copy(chatId = "chat-other"),
        )
        assertEquals(PolicyDecision.Ask(prompt), engine.check(otherSession))
    }

    @Test
    fun deniedApprovalDoesNotCreateGrant() = runBlocking<Unit> {
        val approval = ApprovalRequest("a2", session, prompt, "danger", "run-1")
        var outcome: ApprovalResult? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            outcome = service.requestApproval(approval, 5_000)
        }
        var attempts = 0
        while (!service.isPending(approval.id) && attempts < 200) {
            yield()
            attempts += 1
        }
        assertTrue(service.complete(approval.id, ApprovalResult.Denied))
        job.join()
        assertEquals(ApprovalResult.Denied, outcome)
        assertFalse(grants.isGranted(session, "danger"))
        assertEquals(
            PolicyDecision.Ask(prompt),
            engine.check(request(riskTier = RiskTier.DESTRUCTIVE_OR_EXTERNAL)),
        )
    }

    @Test
    fun revokeClearsGrantsForTheSession() = runBlocking<Unit> {
        val req = request(riskTier = RiskTier.DESTRUCTIVE_OR_EXTERNAL)
        engine.recordApprovalResult(session, "danger", ApprovalResult.AllowedOnce)
        assertEquals(PolicyDecision.Allow, engine.check(req))
        engine.revokeSessionGrants(session)
        assertEquals(PolicyDecision.Ask(prompt), engine.check(req))
        grants.revoke(session)
        assertFalse(grants.isGranted(session, "danger"))
    }

    @Test
    fun privilegedTiersKeepExistingBehaviour() = runBlocking<Unit> {
        val rootTool = PolicyRequest(
            tool = ToolSpec(
                name = "root_shell",
                description = "probe",
                parameters = JsonSchema.empty,
                effect = ToolEffect.WRITE,
                tier = com.botforge.harness.core.PrivilegeTier.ROOT,
                riskTier = RiskTier.READ_ONLY,
            ),
            call = ToolCall(callId = "call-1", name = "root_shell"),
            caller = owner,
            session = session,
        )
        assertEquals(PolicyDecision.Ask("是否允许 Owner 使用工具 root_shell？"), engine.check(rootTool))
        grants.grant(session, "root_shell")
        assertEquals(PolicyDecision.Ask("是否允许 Owner 使用工具 root_shell？"), engine.check(rootTool))
    }

    @Test
    fun riskTierNeverUpgradesDenyForUnprivilegedCallers() = runBlocking<Unit> {
        val memberRead = request(
            toolName = "peek",
            effect = ToolEffect.READ,
            riskTier = RiskTier.READ_ONLY,
            caller = member,
        )
        assertEquals(PolicyDecision.Deny, engine.check(memberRead))
        val memberDestructive = request(
            toolName = "danger",
            effect = ToolEffect.WRITE,
            riskTier = RiskTier.DESTRUCTIVE_OR_EXTERNAL,
            caller = member,
        )
        grants.grant(session, "danger")
        assertEquals(PolicyDecision.Deny, engine.check(memberDestructive))
    }
}
