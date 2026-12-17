package com.botforge.harness.core

import java.util.concurrent.ConcurrentHashMap

class InMemoryToolExecutionLedger(
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ToolExecutionLedger {

    private val entries = ConcurrentHashMap<String, ToolLedgerEntry>()

    override suspend fun record(entry: ToolLedgerEntry) {
        entries[key(entry.runId, entry.callId)] = entry
    }

    override suspend fun findByRun(runId: String): List<ToolLedgerEntry> =
        entries.values
            .filter { it.runId == runId }
            .sortedWith(compareBy<ToolLedgerEntry>({ it.updatedAt }, { it.callId }))

    override suspend fun findByCall(runId: String, callId: String): ToolLedgerEntry? =
        entries[key(runId, callId)]

    override suspend fun markStaleAsUnknown(): Int {
        var changed = 0
        val now = clock()
        for ((mapKey, entry) in entries) {
            if (entry.state != ToolLedgerState.EXECUTING) continue
            val replaced = entries.replace(
                mapKey,
                entry,
                entry.copy(state = ToolLedgerState.UNKNOWN, updatedAt = now),
            )
            if (replaced) changed += 1
        }
        return changed
    }

    private fun key(runId: String, callId: String): String = runId + '\u0000' + callId
}
