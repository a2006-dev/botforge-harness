package com.botforge.harness.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EventEnvelopeRoundTripTest {

    private val session = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-9")

    private fun roundTrip(event: AgentEvent): AgentEvent? =
        event.toEnvelope(1L, 1000L, "run-1", "sess-1").toAgentEvent()

    @Test
    fun runStartedRoundTrips() {
        val event = AgentEvent.RunStarted("run-1", session)
        assertEquals(event, roundTrip(event))
        assertEquals(ChatType.GROUP, (roundTrip(event) as AgentEvent.RunStarted).session.chatType)
    }

    @Test
    fun modelDeltaRoundTrips() {
        val event = AgentEvent.ModelDelta("run-1", "chunk")
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun messageProducedRoundTrips() {
        val event = AgentEvent.MessageProduced("run-1", "final answer")
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun contextCompactedRoundTrips() {
        val event = AgentEvent.ContextCompacted(12, 5)
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun approvalAskedRoundTrips() {
        val event = AgentEvent.ApprovalAsked("a1", "read_file")
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun approvalDecidedRoundTripsForEveryOutcome() {
        val outcomes = listOf(
            ApprovalResult.Allowed,
            ApprovalResult.AllowedOnce,
            ApprovalResult.Denied,
            ApprovalResult.Cancelled,
            ApprovalResult.Unavailable,
            ApprovalResult.Timeout,
        )
        for (outcome in outcomes) {
            val event = AgentEvent.ApprovalDecided("a1", "read_file", outcome)
            assertEquals(event, roundTrip(event))
        }
    }

    @Test
    fun memoryInjectedRoundTrips() {
        val event = AgentEvent.MemoryInjected("run-1", listOf("m1", "m2"), 42)
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun memoryInjectedKeepsDefaultTokenCount() {
        val event = AgentEvent.MemoryInjected("run-1", listOf("m1"))
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun stateChangedRoundTrips() {
        for (state in TurnState.entries) {
            val event = AgentEvent.StateChanged("run-1", state)
            assertEquals(event, roundTrip(event))
        }
    }

    @Test
    fun budgetWarningRoundTrips() {
        val event = AgentEvent.BudgetWarning("run-1", "output_tokens", 80L, 100L)
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun toolRequestedRoundTrips() {
        val call = ToolCall("c1", "read_file", buildJsonObject { put("path", JsonPrimitive("a.txt")) })
        val event = AgentEvent.ToolRequested("run-1", call)
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun toolFinishedRebuildsResultVariantFromKindAndContent() {
        val success = roundTrip(AgentEvent.ToolFinished("run-1", ToolResult.Success("c1", "ok")))
        assertTrue(success is AgentEvent.ToolFinished)
        val finished = success as AgentEvent.ToolFinished
        assertEquals("run-1", finished.runId)
        assertEquals(ToolResult.Success("c1", "ok"), finished.result)

        val failure = roundTrip(AgentEvent.ToolFinished("run-1", ToolResult.Failure("c2", "boom"))) as AgentEvent.ToolFinished
        assertEquals(ToolResult.Failure("c2", "boom"), failure.result)

        val progress = roundTrip(AgentEvent.ToolFinished("run-1", ToolResult.Progress("c3", "50%"))) as AgentEvent.ToolFinished
        assertEquals(ToolResult.Progress("c3", "50%"), progress.result)

        val denied = roundTrip(AgentEvent.ToolFinished("run-1", ToolResult.Denied("c4", "nope"))) as AgentEvent.ToolFinished
        assertEquals(ToolResult.Denied("c4", "nope"), denied.result)
    }

    @Test
    fun runFinishedRebuildsCompletedWithTokenMeasurement() {
        val measurement = TokenMeasurement(inputTokens = 3, outputTokens = 5, totalTokens = 8, estimated = true)
        val event = AgentEvent.RunFinished("run-1", RunResult.Completed("done", measurement))
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun runFinishedRebuildsCompletedWithoutTokenMeasurement() {
        val event = AgentEvent.RunFinished("run-1", RunResult.Completed("done"))
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun runFinishedRebuildsCancelled() {
        val event = AgentEvent.RunFinished("run-1", RunResult.Cancelled("user cancelled"))
        assertEquals(event, roundTrip(event))
    }

    @Test
    fun runFinishedRebuildsFailedFromThrowableToString() {
        val decoded = roundTrip(AgentEvent.RunFinished("run-1", RunResult.Failed(RuntimeException("boom"))))
        assertTrue(decoded is AgentEvent.RunFinished)
        val finished = decoded as AgentEvent.RunFinished
        assertEquals("run-1", finished.runId)
        val result = finished.result
        assertTrue(result is RunResult.Failed)
        assertEquals("java.lang.RuntimeException: boom", (result as RunResult.Failed).error.message)
    }

    @Test
    fun runFinishedRequiresApprovalReturnsNullBecauseSessionIsNotEncoded() {
        val approval = ApprovalRequest(id = "a1", session = session, prompt = "run it?", toolName = "read_file")
        assertNull(roundTrip(AgentEvent.RunFinished("run-1", RunResult.RequiresApproval(approval))))
    }

    @Test
    fun unknownTypeDecodesToNull() {
        val envelope = HarnessEventEnvelope(
            schemaVersion = EVENT_SCHEMA_VERSION,
            runId = "r",
            sessionId = "s",
            seq = 1,
            ts = 1,
            type = "bogus",
            payload = JsonPrimitive("x"),
        )
        assertNull(envelope.toAgentEvent())
    }

    @Test
    fun malformedPayloadDecodesToNullInsteadOfThrowing() {
        val envelope = HarnessEventEnvelope(
            schemaVersion = EVENT_SCHEMA_VERSION,
            runId = "r",
            sessionId = "s",
            seq = 1,
            ts = 1,
            type = "model.delta",
            payload = JsonObject(emptyMap()),
        )
        assertNull(envelope.toAgentEvent())
    }

    @Test
    fun unknownStateNameDecodesToNull() {
        val envelope = HarnessEventEnvelope(
            schemaVersion = EVENT_SCHEMA_VERSION,
            runId = "r",
            sessionId = "s",
            seq = 1,
            ts = 1,
            type = "run.state_changed",
            payload = buildJsonObject {
                put("runId", JsonPrimitive("r"))
                put("state", JsonPrimitive("NOPE"))
            },
        )
        assertNull(envelope.toAgentEvent())
    }
}
