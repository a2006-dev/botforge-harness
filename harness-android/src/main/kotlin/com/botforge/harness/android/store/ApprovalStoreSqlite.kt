package com.botforge.harness.android.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.botforge.harness.core.ApprovalRecord
import com.botforge.harness.core.ApprovalState
import com.botforge.harness.core.ApprovalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ApprovalStoreSqlite(
    context: Context,
    name: String = DATABASE_NAME,
) : SQLiteOpenHelper(context.applicationContext, name, null, SCHEMA_VERSION), ApprovalStore {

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
            CREATE TABLE IF NOT EXISTS $TABLE_APPROVALS (
                $COL_APPROVAL_ID TEXT PRIMARY KEY NOT NULL,
                $COL_RUN_ID TEXT NOT NULL,
                $COL_SESSION_KEY TEXT NOT NULL,
                $COL_TOOL_NAME TEXT NOT NULL,
                $COL_PROMPT TEXT NOT NULL,
                $COL_STATE TEXT NOT NULL,
                $COL_CREATED_AT INTEGER NOT NULL,
                $COL_DECIDED_AT INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_approvals_state ON $TABLE_APPROVALS ($COL_STATE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_approvals_run ON $TABLE_APPROVALS ($COL_RUN_ID)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    }

    override suspend fun create(record: ApprovalRecord) = withContext(Dispatchers.IO) {
        val rowId = writableDatabase.insertOrThrow(TABLE_APPROVALS, null, toValues(record))
        check(rowId != -1L) { "insert failed for approval ${record.approvalId}" }
        Unit
    }

    override suspend fun get(approvalId: String): ApprovalRecord? = withContext(Dispatchers.IO) {
        readableDatabase.query(
            TABLE_APPROVALS,
            COLUMNS,
            "$COL_APPROVAL_ID = ?",
            arrayOf(approvalId),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) readRecord(cursor) else null
        }
    }

    override suspend fun findPending(): List<ApprovalRecord> = withContext(Dispatchers.IO) {
        readableDatabase.query(
            TABLE_APPROVALS,
            COLUMNS,
            "$COL_STATE = ?",
            arrayOf(ApprovalState.PENDING.name),
            null,
            null,
            "$COL_CREATED_AT ASC, $COL_APPROVAL_ID ASC",
        ).use { cursor ->
            val result = ArrayList<ApprovalRecord>(cursor.count)
            while (cursor.moveToNext()) {
                result.add(readRecord(cursor))
            }
            result
        }
    }

    override suspend fun findByRun(runId: String): List<ApprovalRecord> = withContext(Dispatchers.IO) {
        readableDatabase.query(
            TABLE_APPROVALS,
            COLUMNS,
            "$COL_RUN_ID = ?",
            arrayOf(runId),
            null,
            null,
            "$COL_CREATED_AT ASC, $COL_APPROVAL_ID ASC",
        ).use { cursor ->
            val result = ArrayList<ApprovalRecord>(cursor.count)
            while (cursor.moveToNext()) {
                result.add(readRecord(cursor))
            }
            result
        }
    }

    override suspend fun decide(approvalId: String, state: ApprovalState, decidedAt: Long): Boolean =
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply {
                put(COL_STATE, state.name)
                put(COL_DECIDED_AT, decidedAt)
            }
            val rows = writableDatabase.update(
                TABLE_APPROVALS,
                values,
                "$COL_APPROVAL_ID = ? AND $COL_STATE = ?",
                arrayOf(approvalId, ApprovalState.PENDING.name),
            )
            rows > 0
        }

    override suspend fun delete(approvalId: String) = withContext(Dispatchers.IO) {
        writableDatabase.delete(TABLE_APPROVALS, "$COL_APPROVAL_ID = ?", arrayOf(approvalId))
        Unit
    }

    private fun toValues(record: ApprovalRecord): ContentValues = ContentValues().apply {
        put(COL_APPROVAL_ID, record.approvalId)
        put(COL_RUN_ID, record.runId)
        put(COL_SESSION_KEY, SessionKeyCodec.encode(record.session))
        put(COL_TOOL_NAME, record.toolName)
        put(COL_PROMPT, record.prompt)
        put(COL_STATE, record.state.name)
        put(COL_CREATED_AT, record.createdAt)
        put(COL_DECIDED_AT, record.decidedAt)
    }

    private fun readRecord(cursor: Cursor): ApprovalRecord {
        val sessionKey = cursor.getString(cursor.getColumnIndexOrThrow(COL_SESSION_KEY))
        val session = SessionKeyCodec.decode(sessionKey)
            ?: throw IllegalStateException("malformed session_key: $sessionKey")
        val rawState = cursor.getString(cursor.getColumnIndexOrThrow(COL_STATE))
        val state = ApprovalState.entries.firstOrNull { it.name == rawState }
            ?: throw IllegalStateException("unknown approval state: $rawState")
        val decidedAtIndex = cursor.getColumnIndexOrThrow(COL_DECIDED_AT)
        return ApprovalRecord(
            approvalId = cursor.getString(cursor.getColumnIndexOrThrow(COL_APPROVAL_ID)),
            runId = cursor.getString(cursor.getColumnIndexOrThrow(COL_RUN_ID)),
            session = session,
            toolName = cursor.getString(cursor.getColumnIndexOrThrow(COL_TOOL_NAME)),
            prompt = cursor.getString(cursor.getColumnIndexOrThrow(COL_PROMPT)),
            state = state,
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(COL_CREATED_AT)),
            decidedAt = if (cursor.isNull(decidedAtIndex)) null else cursor.getLong(decidedAtIndex),
        )
    }

    companion object {
        const val DATABASE_NAME = "harness-approvals.db"
        const val SCHEMA_VERSION = 1

        const val TABLE_APPROVALS = "approvals"
        const val COL_APPROVAL_ID = "approval_id"
        const val COL_RUN_ID = "run_id"
        const val COL_SESSION_KEY = "session_key"
        const val COL_TOOL_NAME = "tool_name"
        const val COL_PROMPT = "prompt"
        const val COL_STATE = "state"
        const val COL_CREATED_AT = "created_at"
        const val COL_DECIDED_AT = "decided_at"

        private val COLUMNS = arrayOf(
            COL_APPROVAL_ID,
            COL_RUN_ID,
            COL_SESSION_KEY,
            COL_TOOL_NAME,
            COL_PROMPT,
            COL_STATE,
            COL_CREATED_AT,
            COL_DECIDED_AT,
        )
    }
}
