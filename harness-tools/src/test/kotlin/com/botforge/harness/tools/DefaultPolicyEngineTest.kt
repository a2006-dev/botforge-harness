package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalMode
import com.botforge.harness.core.ApprovalPolicy
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.PlatformRole
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import com.botforge.harness.tools.DefaultPolicyEngine.Decision
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DefaultPolicyEngineTest {

    private val engine = DefaultPolicyEngine()
    private val owner = UserIdentity("owner", "Owner", isOwner = true)
    private val admin = UserIdentity("admin", "Admin", roles = setOf(PlatformRole.ADMIN))
    private val member = UserIdentity("member", "Member", roles = setOf(PlatformRole.MEMBER))
    private val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")
    private val ownerPrompt = "是否允许 Owner 使用工具 probe？"

    private fun request(effect: ToolEffect = ToolEffect.READ, caller: UserIdentity = member) = PolicyRequest(
        tool = ToolSpec(name = "probe", description = "probe", parameters = JsonSchema.empty, effect = effect),
        call = ToolCall(callId = "call-1", name = "probe"),
        caller = caller,
        session = session,
    )

    @Test
    fun tableFollowsImplementedOrder() {
        assertEquals(Decision.ASK, engine.table(ToolEffect.READ, PrivilegeTier.ROOT, ApprovalMode.ADMIN, true, true))
        assertEquals(Decision.DENY, engine.table(ToolEffect.READ, PrivilegeTier.SHIZUKU, ApprovalMode.EVERYONE, false, true))
        assertEquals(Decision.ALLOW, engine.table(ToolEffect.READ, PrivilegeTier.NORMAL, ApprovalMode.ADMIN, true, false))
        assertEquals(Decision.ALLOW, engine.table(ToolEffect.READ, PrivilegeTier.NORMAL, ApprovalMode.ADMIN, false, true))
        assertEquals(Decision.ALLOW, engine.table(ToolEffect.READ, PrivilegeTier.NORMAL, ApprovalMode.EVERYONE, false, false))
        assertEquals(Decision.DENY, engine.table(ToolEffect.READ, PrivilegeTier.NORMAL, ApprovalMode.ADMIN, false, false))
        assertEquals(Decision.ASK, engine.table(ToolEffect.WRITE, PrivilegeTier.NORMAL, ApprovalMode.EVERYONE, true, true))
        assertEquals(Decision.ALLOW, engine.table(ToolEffect.WRITE, PrivilegeTier.NORMAL, ApprovalMode.EVERYONE, false, true))
        assertEquals(Decision.ASK, engine.table(ToolEffect.WRITE, PrivilegeTier.NORMAL, ApprovalMode.ADMIN, false, true))
        assertEquals(Decision.DENY, engine.table(ToolEffect.WRITE, PrivilegeTier.NORMAL, ApprovalMode.EVERYONE, false, false))
    }

    @Test
    fun effectiveModeAndIsManager() {
        assertEquals(ApprovalMode.ADMIN, engine.effectiveMode(ApprovalMode.INHERIT))
        assertEquals(ApprovalMode.EVERYONE, engine.effectiveMode(ApprovalMode.EVERYONE))
        assertTrue(engine.isManager(request(caller = owner)))
        assertTrue(engine.isManager(request(caller = admin)))
        assertFalse(engine.isManager(request(caller = member)))
    }

    @Test
    fun decideMapsAskThroughSessionPolicyAndNamesCaller() {
        val ownerWrite = request(effect = ToolEffect.WRITE, caller = owner)
        assertEquals(PolicyDecision.Ask(ownerPrompt), engine.decide(ownerWrite, ApprovalPolicy.ASK))
        assertEquals(PolicyDecision.Deny, engine.decide(ownerWrite, ApprovalPolicy.NEVER))
        assertEquals(PolicyDecision.Allow, engine.decide(request(caller = owner), ApprovalPolicy.NEVER))
        assertEquals(PolicyDecision.Deny, engine.decide(request(ToolEffect.WRITE), ApprovalPolicy.ASK))
        val anonymous = UserIdentity("u9", null, roles = setOf(PlatformRole.ADMIN))
        assertEquals("是否允许 u9 使用工具 probe？", engine.askPrompt(request(ToolEffect.WRITE, anonymous)))
    }

    @Test
    fun checkUsesDefaultAndPerSessionApprovalPolicy() {
        val ownerWrite = request(effect = ToolEffect.WRITE, caller = owner)
        val perSession = DefaultPolicyEngine { key ->
            if (key.chatId == "chat-1") ApprovalPolicy.NEVER else ApprovalPolicy.ASK
        }
        runBlocking {
            assertEquals(PolicyDecision.Ask(ownerPrompt), engine.check(ownerWrite))
            assertEquals(PolicyDecision.Deny, perSession.check(ownerWrite))
            val other = ownerWrite.copy(session = session.copy(chatId = "chat-2"))
            assertEquals(PolicyDecision.Ask(ownerPrompt), perSession.check(other))
        }
    }
}
