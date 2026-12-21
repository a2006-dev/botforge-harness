package com.botforge.harness.android.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.botforge.harness.core.ToolExecutionLedger
import com.botforge.harness.core.ToolLedgerEntry
import com.botforge.harness.core.ToolLedgerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ToolLedgerSqlite(
    context: Context,
    name: String = DATABASE_NAME,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : SQLiteOpenHelper(context.applicationContext, name, null, SCHEMA_VERSION), ToolExecutionLedger {

    init {
        try {
            setWriteAheadLoggingEnabled(true)
        } catch (_: Exception) {
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        applyBusyTimeout(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        applyBusyTimeout(db)
    }

    private fun applyBusyTimeout(db: SQLiteDatabase) {
        try {
            db.rawQuery("PRAGMA busy_timeout = 5000", null).use { it.moveToFirst() }
        } catch (_: Exception) {
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (!columnExists(db, TABLE_LEDGER, COL_ARGS_HASH)) {
            db.execSQL("ALTER TABLE $TABLE_LEDGER ADD COLUMN $COL_ARGS_HASH TEXT NOT NULL DEFAULT ''")
        }
        if (!columnExists(db, TABLE_LEDGER, COL_IDEMPOTENCY_KEY)) {
            db.execSQL("ALTER TABLE $TABLE_LEDGER ADD COLUMN $COL_IDEMPOTENCY_KEY TEXT NOT NULL DEFAULT ''")
        }
        createTable(db)
    }

    private fun columnExists(db: SQLiteDatabase, table: String, column: String): Boolean {
        var found = false
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIndex >= 0 && cursor.getString(nameIndex) == column) found = true
            }
        }
        return found
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    }

    override suspend fun record(entry: ToolLedgerEntry) = withContext(Dispatchers.IO) {
        val rowId = writableDatabase.insertWithOnConflict(
            TABLE_LEDGER,
            null,
            toValues(entry),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        check(rowId != -1L) { "ledger write failed for tool call ${entry.callId}" }
        Unit
    }

    override suspend fun findByRun(runId: String): List<ToolLedgerEntry> = withContext(Dispatchers.IO) {
        readableDatabase.query(
            TABLE_LEDGER,
            COLUMNS,
            "$COL_RUN_ID = ?",
            arrayOf(runId),
            null,
            null,
            "$COL_UPDATED_AT ASC, $COL_CALL_ID ASC",
        ).use { cursor ->
            val result = ArrayList<ToolLedgerEntry>(cursor.count)
            while (cursor.moveToNext()) {
                result.add(readEntry(cursor))
            }
            result
        }
    }

    override suspend fun findByCall(runId: String, callId: String): ToolLedgerEntry? =
        withContext(Dispatchers.IO) {
            readableDatabase.query(
                TABLE_LEDGER,
                COLUMNS,
                "$COL_RUN_ID = ? AND $COL_CALL_ID = ?",
                arrayOf(runId, callId),
                null,
                null,
                null,
                "1",
            ).use { cursor ->
                if (cursor.moveToFirst()) readEntry(cursor) else null
            }
        }

    override suspend fun markStaleAsUnknown(): Int = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(COL_STATE, ToolLedgerState.UNKNOWN.name)
            put(COL_UPDATED_AT, clock())
        }
        writableDatabase.update(
            TABLE_LEDGER,
            values,
            "$COL_STATE = ?",
            arrayOf(ToolLedgerState.EXECUTING.name),
        )
    }

    private fun createTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LEDGER (
                $COL_RUN_ID TEXT NOT NULL,
                $COL_CALL_ID TEXT NOT NULL,
                $COL_TOOL_NAME TEXT NOT NULL,
                $COL_STATE TEXT NOT NULL,
                $COL_UPDATED_AT INTEGER NOT NULL,
                $COL_RESULT_SUMMARY TEXT,
                $COL_ARGS_HASH TEXT NOT NULL DEFAULT '',
                $COL_IDEMPOTENCY_KEY TEXT NOT NULL DEFAULT '',
                PRIMARY KEY ($COL_RUN_ID, $COL_CALL_ID)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_ledger_state ON $TABLE_LEDGER ($COL_STATE)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_ledger_idempotency ON $TABLE_LEDGER ($COL_IDEMPOTENCY_KEY)",
        )
    }

    private fun toValues(entry: ToolLedgerEntry): ContentValues = ContentValues().apply {
        put(COL_RUN_ID, entry.runId)
        put(COL_CALL_ID, entry.callId)
        put(COL_TOOL_NAME, entry.toolName)
        put(COL_STATE, entry.state.name)
        put(COL_UPDATED_AT, entry.updatedAt)
        put(COL_RESULT_SUMMARY, entry.resultSummary)
        put(COL_ARGS_HASH, entry.argsHash)
        put(COL_IDEMPOTENCY_KEY, entry.idempotencyKey)
    }

    private fun readEntry(cursor: Cursor): ToolLedgerEntry {
        val state = cursor.getString(cursor.getColumnIndexOrThrow(COL_STATE))
        val ledgerState = ToolLedgerState.entries.firstOrNull { it.name == state }
            ?: throw IllegalStateException("unknown tool ledger state: $state")
        val summaryIndex = cursor.getColumnIndexOrThrow(COL_RESULT_SUMMARY)
        return ToolLedgerEntry(
            runId = cursor.getString(cursor.getColumnIndexOrThrow(COL_RUN_ID)),
            callId = cursor.getString(cursor.getColumnIndexOrThrow(COL_CALL_ID)),
            toolName = cursor.getString(cursor.getColumnIndexOrThrow(COL_TOOL_NAME)),
            state = ledgerState,
            updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow(COL_UPDATED_AT)),
            resultSummary = if (cursor.isNull(summaryIndex)) null else cursor.getString(summaryIndex),
            argsHash = cursor.getString(cursor.getColumnIndexOrThrow(COL_ARGS_HASH)),
            idempotencyKey = cursor.getString(cursor.getColumnIndexOrThrow(COL_IDEMPOTENCY_KEY)),
        )
    }

    companion object {
        const val DATABASE_NAME = "tool_ledger.db"
        const val SCHEMA_VERSION = 2

        const val TABLE_LEDGER = "tool_ledger"
        const val COL_RUN_ID = "run_id"
        const val COL_CALL_ID = "call_id"
        const val COL_TOOL_NAME = "tool_name"
        const val COL_STATE = "state"
        const val COL_UPDATED_AT = "updated_at"
        const val COL_RESULT_SUMMARY = "result_summary"
        const val COL_ARGS_HASH = "args_hash"
        const val COL_IDEMPOTENCY_KEY = "idempotency_key"

        private val COLUMNS = arrayOf(
            COL_RUN_ID,
            COL_CALL_ID,
            COL_TOOL_NAME,
            COL_STATE,
            COL_UPDATED_AT,
            COL_RESULT_SUMMARY,
            COL_ARGS_HASH,
            COL_IDEMPOTENCY_KEY,
        )
    }
}
