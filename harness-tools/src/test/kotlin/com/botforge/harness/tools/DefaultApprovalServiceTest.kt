package com.botforge.harness.tools

import com.botforge.harness.core.ApprovalPolicy
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.SessionKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DefaultApprovalServiceTest {

    private val service = DefaultApprovalService()
    private val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")

    private fun approval(id: String) = ApprovalRequest(
        id = id,
        session = session,
        prompt = "允许吗？",
        toolName = "probe",
    )

    @Test
    fun zeroTimeoutReturnsTimeoutAndLeavesNoPendingEntry() {
        runBlocking {
            assertEquals(ApprovalResult.Timeout, service.requestApproval(approval("a1"), 0))
        }
        assertFalse(service.isPending("a1"))
    }

    @Test
    fun unknownIdsAreNotPendingAndCannotBeCompletedOrCancelled() {
        assertFalse(service.isPending("missing"))
        assertFalse(service.complete("missing", ApprovalResult.Allowed))
        assertFalse(service.cancel("missing"))
        assertEquals(60_000L, DefaultApprovalService.DEFAULT_APPROVAL_TIMEOUT_MS)
    }
}

class ApprovalDeciderTest {

    private val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")

    private class RecordingService(private val reply: ApprovalResult) : ApprovalService {
        val calls = mutableListOf<Pair<ApprovalRequest, Long>>()
        override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult {
            calls.add(approval to timeoutMs)
            return reply
        }
    }

    private fun request(id: String = "a1") = ApprovalRequest(
        id = id,
        session = session,
        prompt = "允许吗？",
        toolName = "probe",
    )

    @Test
    fun neverPolicyDeniesWithoutAskingTheService() {
        val recorder = RecordingService(ApprovalResult.Allowed)
        val decider = ApprovalDecider(policy = { ApprovalPolicy.NEVER }, service = recorder)
        runBlocking {
            assertEquals(ApprovalResult.Denied, decider.decide(request(), 1_234))
        }
        assertTrue(recorder.calls.isEmpty())
        assertEquals("用户拒绝", decider.denialReason(ApprovalResult.Denied))
    }

    @Test
    fun askPolicyForwardsRequestAndTimeoutToTheService() {
        val recorder = RecordingService(ApprovalResult.AllowedOnce)
        val decider = ApprovalDecider(policy = { ApprovalPolicy.ASK }, service = recorder)
        runBlocking {
            assertEquals(ApprovalResult.AllowedOnce, decider.decide(request(), 4321))
        }
        assertEquals(listOf(request() to 4321L), recorder.calls)
    }

    @Test
    fun defaultPolicyAsksWithDefaultTimeout() {
        val recorder = RecordingService(ApprovalResult.Timeout)
        val decider = ApprovalDecider(service = recorder)
        runBlocking {
            assertEquals(ApprovalResult.Timeout, decider.decide(request()))
        }
        assertEquals(listOf(request() to 60_000L), recorder.calls)
    }

    @Test
    fun policyReceivesTheRequestSession() {
        val seen = mutableListOf<SessionKey>()
        val decider = ApprovalDecider(
            policy = { key ->
                seen.add(key)
                ApprovalPolicy.NEVER
            },
            service = RecordingService(ApprovalResult.Allowed),
        )
        runBlocking {
            decider.decide(request().copy(session = session.copy(chatId = "chat-9")), 0)
        }
        assertEquals(listOf(session.copy(chatId = "chat-9")), seen)
    }

    @Test
    fun denialReasonIsNullForApprovedResultsAndExactForRejections() {
        val decider = ApprovalDecider(service = RecordingService(ApprovalResult.Allowed))
        assertNull(decider.denialReason(ApprovalResult.Allowed))
        assertNull(decider.denialReason(ApprovalResult.AllowedOnce))
        assertEquals("用户拒绝", decider.denialReason(ApprovalResult.Denied))
        assertEquals("审批已撤回", decider.denialReason(ApprovalResult.Cancelled))
        assertEquals("当前会话无法审批", decider.denialReason(ApprovalResult.Unavailable))
        assertEquals("审批超时", decider.denialReason(ApprovalResult.Timeout))
    }
}
