package com.botforge.harness.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EventEnvelopeReplayTest {

    private val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")

    private fun events(runId: String): List<AgentEvent> = listOf(
        AgentEvent.RunStarted(runId, session),
        AgentEvent.ModelDelta(runId, "hello"),
        AgentEvent.MessageProduced(runId, "hi there"),
        AgentEvent.ContextCompacted(10, 4),
        AgentEvent.RunFinished(runId, RunResult.Completed("hi there")),
    )

    @Test
    fun recordedEventsGetMonotonicSeqPerSession() {
        val journal = EventJournal()
        val recorded = events("run-1").map { journal.record("session-1", "run-1", it) }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), recorded.map { it.seq })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L).sorted(), recorded.map { it.seq }.sorted())
        assertEquals(5L, journal.lastSeq("session-1"))
        assertEquals(0L, journal.lastSeq("session-2"))
        assertEquals(
            listOf("run.started", "model.delta", "message.produced", "context.compacted", "run.finished"),
            recorded.map { it.type },
        )
        assertTrue(recorded.all { it.schemaVersion == EVENT_SCHEMA_VERSION })
        assertEquals(EVENT_SCHEMA_VERSION, 1)
        assertTrue(recorded.all { it.sessionId == "session-1" && it.runId == "run-1" })
    }

    @Test
    fun replayReturnsOnlyEnvelopesAfterTheGivenSeq() {
        val journal = EventJournal()
        events("run-1").forEach { journal.record("session-1", "run-1", it) }
        val replayed = journal.replay("session-1", 2)
        assertEquals(listOf(3L, 4L, 5L), replayed.map { it.seq })
        assertTrue(journal.replay("session-1", 5).isEmpty())
        assertTrue(journal.replay("other-session", 0).isEmpty())
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), journal.replay("session-1", 0).map { it.seq })
    }

    @Test
    fun ringBufferEvictsOldestEntriesWhenCapacityExceeded() {
        val journal = EventJournal(capacity = 3)
        val runId = "run-1"
        val recorded = (1..5).map { index ->
            journal.record("session-1", runId, AgentEvent.ModelDelta(runId, "delta-$index"))
        }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), recorded.map { it.seq })
        assertEquals(5L, journal.lastSeq("session-1"))
        val kept = journal.replay("session-1", 0)
        assertEquals(listOf(3L, 4L, 5L), kept.map { it.seq })
        assertEquals(3, journal.size("session-1"))
    }

    @Test
    fun sessionsHaveIndependentSequences() {
        val journal = EventJournal()
        val runId = "run-1"
        assertEquals(1L, journal.record("a", runId, AgentEvent.ModelDelta(runId, "x")).seq)
        assertEquals(1L, journal.record("b", runId, AgentEvent.ModelDelta(runId, "y")).seq)
        assertEquals(2L, journal.record("a", runId, AgentEvent.ModelDelta(runId, "z")).seq)
        assertEquals(listOf(1L, 2L), journal.replay("a", 0).map { it.seq })
        assertEquals(listOf(1L), journal.replay("b", 0).map { it.seq })
    }

    @Test
    fun envelopeTypesCoverToolAndApprovalVariants() {
        val journal = EventJournal()
        val runId = "run-1"
        val call = ToolCall("c1", "read_file")
        val types = listOf(
            AgentEvent.ToolRequested(runId, call),
            AgentEvent.ToolFinished(runId, ToolResult.Success("c1", "ok")),
            AgentEvent.ApprovalAsked("a1", "read_file"),
            AgentEvent.ApprovalDecided("a1", "read_file", ApprovalResult.AllowedOnce),
        ).map { journal.record("session-1", runId, it).type }
        assertEquals(
            listOf("tool.requested", "tool.finished", "approval.asked", "approval.decided"),
            types,
        )
    }
}
