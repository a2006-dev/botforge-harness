package com.botforge.harness.android.store

import android.content.Context
import com.botforge.harness.core.ToolLedgerEntry
import com.botforge.harness.core.ToolLedgerState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class ToolLedgerSqliteIdempotencyTest {

    private lateinit var context: Context
    private lateinit var ledger: ToolLedgerSqlite

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(DB_NAME)
        ledger = ToolLedgerSqlite(context, DB_NAME)
    }

    @After
    fun tearDown() {
        ledger.close()
        context.deleteDatabase(DB_NAME)
    }

    @Test
    fun idempotencyFieldsRoundTrip() = runBlocking {
        ledger.record(
            ToolLedgerEntry(
                runId = "run-1",
                callId = "c1",
                toolName = "write_file",
                state = ToolLedgerState.SUCCEEDED,
                updatedAt = 10L,
                resultSummary = "ok",
                argsHash = "h1",
                idempotencyKey = "k1",
            ),
        )
        val stored = ledger.findByCall("run-1", "c1")
        assertNotNull(stored)
        assertEquals("h1", stored?.argsHash)
        assertEquals("k1", stored?.idempotencyKey)
        assertEquals("ok", stored?.resultSummary)
    }

    @Test
    fun defaultIdempotencyFieldsRoundTripAsEmpty() = runBlocking {
        ledger.record(
            ToolLedgerEntry(
                runId = "run-2",
                callId = "c2",
                toolName = "read_file",
                state = ToolLedgerState.FAILED,
                updatedAt = 20L,
            ),
        )
        val stored = ledger.findByCall("run-2", "c2")
        assertNotNull(stored)
        assertEquals("", stored?.argsHash)
        assertEquals("", stored?.idempotencyKey)
    }

    companion object {
        private const val DB_NAME = "ledger_idem_test.db"
    }
}
