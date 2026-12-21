package com.botforge.harness.android.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunState
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.ToolCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class RunStoreSqlite(
    context: Context,
    name: String = DATABASE_NAME,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
) : SQLiteOpenHelper(context.applicationContext, name, null, SCHEMA_VERSION), TaskStore {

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
        db.execSQL(
            """
            CREATE TABLE $TABLE_RUNS (
                $COL_RUN_ID TEXT PRIMARY KEY NOT NULL,
                $COL_SESSION_KEY TEXT NOT NULL,
                $COL_STATE TEXT NOT NULL,
                $COL_TURNS INTEGER NOT NULL DEFAULT 0,
                $COL_LAST_MESSAGE TEXT,
                $COL_PENDING_TOOL_CALLS TEXT NOT NULL DEFAULT '[]',
                $COL_CREATED_AT INTEGER NOT NULL,
                $COL_UPDATED_AT INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_runs_state ON $TABLE_RUNS ($COL_STATE)")
        db.execSQL("CREATE INDEX idx_runs_session ON $TABLE_RUNS ($COL_SESSION_KEY)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    }

    override suspend fun create(run: RunRecord) = withContext(Dispatchers.IO) {
        val rowId = writableDatabase.insertOrThrow(TABLE_RUNS, null, toValues(run))
        check(rowId != -1L) { "insert failed for run ${run.runId}" }
        Unit
    }

    override suspend fun update(run: RunRecord) = withContext(Dispatchers.IO) {
        val rows = writableDatabase.update(
            TABLE_RUNS,
            toValues(run),
            "$COL_RUN_ID = ?",
            arrayOf(run.runId),
        )
        if (rows == 0) throw NoSuchElementException("run not found: ${run.runId}")
        Unit
    }

    override suspend fun get(runId: String): RunRecord? = withContext(Dispatchers.IO) {
        readableDatabase.query(
            TABLE_RUNS,
            COLUMNS,
            "$COL_RUN_ID = ?",
            arrayOf(runId),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) readRecord(cursor) else null
        }
    }

    override suspend fun findIncomplete(): List<RunRecord> = withContext(Dispatchers.IO) {
        readableDatabase.query(
            TABLE_RUNS,
            COLUMNS,
            "$COL_STATE IN (?, ?)",
            arrayOf(RunState.RUNNING.name, RunState.AWAITING_APPROVAL.name),
            null,
            null,
            "$COL_UPDATED_AT ASC, $COL_CREATED_AT ASC",
        ).use { cursor ->
            val result = ArrayList<RunRecord>(cursor.count)
            while (cursor.moveToNext()) {
                result.add(readRecord(cursor))
            }
            result
        }
    }

    override suspend fun delete(runId: String) = withContext(Dispatchers.IO) {
        writableDatabase.delete(TABLE_RUNS, "$COL_RUN_ID = ?", arrayOf(runId))
        Unit
    }

    private fun toValues(run: RunRecord): ContentValues = ContentValues().apply {
        put(COL_RUN_ID, run.runId)
        put(COL_SESSION_KEY, SessionKeyCodec.encode(run.session))
        put(COL_STATE, run.state.name)
        put(COL_TURNS, run.turns)
        put(COL_LAST_MESSAGE, run.lastMessage)
        put(COL_PENDING_TOOL_CALLS, json.encodeToString(run.pendingToolCalls))
        put(COL_CREATED_AT, run.createdAt)
        put(COL_UPDATED_AT, run.updatedAt)
    }

    private fun readRecord(cursor: Cursor): RunRecord {
        val sessionKey = cursor.getString(cursor.getColumnIndexOrThrow(COL_SESSION_KEY))
        val session = SessionKeyCodec.decode(sessionKey)
            ?: throw IllegalStateException("malformed session_key: $sessionKey")
        val state = cursor.getString(cursor.getColumnIndexOrThrow(COL_STATE))
        val runState = RunState.entries.firstOrNull { it.name == state }
            ?: throw IllegalStateException("unknown run state: $state")
        val lastMessageIndex = cursor.getColumnIndexOrThrow(COL_LAST_MESSAGE)
        return RunRecord(
            runId = cursor.getString(cursor.getColumnIndexOrThrow(COL_RUN_ID)),
            session = session,
            state = runState,
            turns = cursor.getInt(cursor.getColumnIndexOrThrow(COL_TURNS)),
            lastMessage = if (cursor.isNull(lastMessageIndex)) null else cursor.getString(lastMessageIndex),
            pendingToolCalls = decodeToolCalls(cursor.getString(cursor.getColumnIndexOrThrow(COL_PENDING_TOOL_CALLS))),
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(COL_CREATED_AT)),
            updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow(COL_UPDATED_AT)),
        )
    }

    private fun decodeToolCalls(raw: String?): List<ToolCall> {
        if (raw.isNullOrBlank()) return emptyList()
        return json.decodeFromString<List<ToolCall>>(raw)
    }

    companion object {
        const val DATABASE_NAME = "harness.db"
        const val SCHEMA_VERSION = 1

        const val TABLE_RUNS = "runs"
        const val COL_RUN_ID = "run_id"
        const val COL_SESSION_KEY = "session_key"
        const val COL_STATE = "state"
        const val COL_TURNS = "turns"
        const val COL_LAST_MESSAGE = "last_message"
        const val COL_PENDING_TOOL_CALLS = "pending_tool_calls"
        const val COL_CREATED_AT = "created_at"
        const val COL_UPDATED_AT = "updated_at"

        private val COLUMNS = arrayOf(
            COL_RUN_ID,
            COL_SESSION_KEY,
            COL_STATE,
            COL_TURNS,
            COL_LAST_MESSAGE,
            COL_PENDING_TOOL_CALLS,
            COL_CREATED_AT,
            COL_UPDATED_AT,
        )
    }
}
