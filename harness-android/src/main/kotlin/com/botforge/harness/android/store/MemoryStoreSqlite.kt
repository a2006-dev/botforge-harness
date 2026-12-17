package com.botforge.harness.android.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class StoredMemoryMessage(
    val session: SessionKey,
    val messageId: String,
    val role: String,
    val text: String,
    val toolCallId: String? = null,
    val createdAt: Long = 0L,
    val toolCalls: List<ToolCall> = emptyList(),
)

interface MemoryMessageStore {
    suspend fun append(message: StoredMemoryMessage)
    suspend fun read(session: SessionKey): List<StoredMemoryMessage>
    suspend fun deleteOldest(session: SessionKey, keep: Int): Int
    suspend fun appendMemory(record: StoredMemoryRecord)
    suspend fun readMemories(session: SessionKey, limit: Int): List<StoredMemoryRecord>
    suspend fun closeStore()
}

data class StoredMemoryRecord(
    val session: SessionKey,
    val dedupKey: String,
    val text: String,
    val createdAt: Long = 0L,
)

class MemoryStoreSqlite(
    context: Context,
    name: String = DATABASE_NAME,
) : SQLiteOpenHelper(context.applicationContext, name, null, SCHEMA_VERSION), MemoryMessageStore {

    override fun onCreate(db: SQLiteDatabase) {
        createTable(db)
        createMemoryTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $TABLE_MESSAGES ADD COLUMN $COL_TOOL_CALL_JSON TEXT")
        }
        if (oldVersion < 3) {
            createMemoryTable(db)
        }
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    }

    override suspend fun append(message: StoredMemoryMessage) = withContext(Dispatchers.IO) {
        val rowId = writableDatabase.insertOrThrow(TABLE_MESSAGES, null, toValues(message))
        check(rowId != -1L) { "insert failed for message ${message.messageId}" }
        Unit
    }

    override suspend fun read(session: SessionKey): List<StoredMemoryMessage> =
        withContext(Dispatchers.IO) {
            readableDatabase.query(
                TABLE_MESSAGES,
                COLUMNS,
                "$COL_SESSION_KEY = ?",
                arrayOf(SessionKeyCodec.encode(session)),
                null,
                null,
                "$COL_SEQUENCE ASC",
            ).use { cursor ->
                val result = ArrayList<StoredMemoryMessage>(cursor.count)
                while (cursor.moveToNext()) {
                    result.add(readMessage(cursor))
                }
                result
            }
        }

    override suspend fun deleteOldest(session: SessionKey, keep: Int): Int =
        withContext(Dispatchers.IO) {
            val keepCount = if (keep < 0) 0 else keep
            val sequences = readableDatabase.query(
                TABLE_MESSAGES,
                arrayOf(COL_SEQUENCE),
                "$COL_SESSION_KEY = ?",
                arrayOf(SessionKeyCodec.encode(session)),
                null,
                null,
                "$COL_SEQUENCE ASC",
            ).use { cursor ->
                val result = ArrayList<Long>(cursor.count)
                while (cursor.moveToNext()) {
                    result.add(cursor.getLong(cursor.getColumnIndexOrThrow(COL_SEQUENCE)))
                }
                result
            }
            if (sequences.size <= keepCount) return@withContext 0
            val deleteCount = sequences.size - keepCount
            val placeholders = ArrayList<String>(deleteCount)
            val arguments = ArrayList<String>(deleteCount)
            for (index in 0 until deleteCount) {
                placeholders.add("?")
                arguments.add(sequences[index].toString())
            }
            writableDatabase.delete(
                TABLE_MESSAGES,
                "$COL_SEQUENCE IN (${placeholders.joinToString(",")})",
                arguments.toTypedArray(),
            )
        }

    override suspend fun closeStore() = withContext(Dispatchers.IO) {
        close()
        Unit
    }

    override suspend fun appendMemory(record: StoredMemoryRecord) = withContext(Dispatchers.IO) {
        writableDatabase.insertWithOnConflict(
            TABLE_RECORDS,
            null,
            toMemoryValues(record),
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        Unit
    }

    override suspend fun readMemories(session: SessionKey, limit: Int): List<StoredMemoryRecord> =
        withContext(Dispatchers.IO) {
            val limitCount = if (limit <= 0) 0 else limit
            if (limitCount == 0) return@withContext emptyList<StoredMemoryRecord>()
            readableDatabase.query(
                TABLE_RECORDS,
                MEMORY_COLUMNS,
                "$COL_SESSION_KEY = ?",
                arrayOf(SessionKeyCodec.encode(session)),
                null,
                null,
                "$COL_RECORD_ID ASC",
                limitCount.toString(),
            ).use { cursor ->
                val result = ArrayList<StoredMemoryRecord>(cursor.count)
                while (cursor.moveToNext()) {
                    result.add(readMemoryRecord(cursor))
                }
                result
            }
        }

    private fun createTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_MESSAGES (
                $COL_SEQUENCE INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_SESSION_KEY TEXT NOT NULL,
                $COL_MESSAGE_ID TEXT NOT NULL,
                $COL_ROLE TEXT NOT NULL,
                $COL_TEXT TEXT NOT NULL,
                $COL_TOOL_CALL_ID TEXT,
                $COL_TOOL_CALL_JSON TEXT,
                $COL_CREATED_AT INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_memory_messages_session ON $TABLE_MESSAGES ($COL_SESSION_KEY, $COL_SEQUENCE)",
        )
    }

    private fun createMemoryTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_RECORDS (
                $COL_RECORD_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_SESSION_KEY TEXT NOT NULL,
                $COL_DEDUP_KEY TEXT NOT NULL,
                $COL_RECORD_TEXT TEXT NOT NULL,
                $COL_CREATED_AT INTEGER NOT NULL,
                UNIQUE ($COL_SESSION_KEY, $COL_DEDUP_KEY)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_memory_records_session ON $TABLE_RECORDS ($COL_SESSION_KEY, $COL_RECORD_ID)",
        )
    }

    private fun toMemoryValues(record: StoredMemoryRecord): ContentValues = ContentValues().apply {
        put(COL_SESSION_KEY, SessionKeyCodec.encode(record.session))
        put(COL_DEDUP_KEY, record.dedupKey)
        put(COL_RECORD_TEXT, record.text)
        put(COL_CREATED_AT, record.createdAt)
    }

    private fun readMemoryRecord(cursor: Cursor): StoredMemoryRecord {
        val rawSession = cursor.getString(cursor.getColumnIndexOrThrow(COL_SESSION_KEY))
        val session = SessionKeyCodec.decode(rawSession)
            ?: throw IllegalStateException("malformed session_key: $rawSession")
        return StoredMemoryRecord(
            session = session,
            dedupKey = cursor.getString(cursor.getColumnIndexOrThrow(COL_DEDUP_KEY)),
            text = cursor.getString(cursor.getColumnIndexOrThrow(COL_RECORD_TEXT)),
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(COL_CREATED_AT)),
        )
    }

    private fun toValues(message: StoredMemoryMessage): ContentValues = ContentValues().apply {
        put(COL_SESSION_KEY, SessionKeyCodec.encode(message.session))
        put(COL_MESSAGE_ID, message.messageId)
        put(COL_ROLE, message.role)
        put(COL_TEXT, message.text)
        put(COL_TOOL_CALL_ID, message.toolCallId)
        put(COL_TOOL_CALL_JSON, json.encodeToString(message.toolCalls))
        put(COL_CREATED_AT, message.createdAt)
    }

    private fun readMessage(cursor: Cursor): StoredMemoryMessage {
        val rawSession = cursor.getString(cursor.getColumnIndexOrThrow(COL_SESSION_KEY))
        val session = SessionKeyCodec.decode(rawSession)
            ?: throw IllegalStateException("malformed session_key: $rawSession")
        val toolCallIdIndex = cursor.getColumnIndexOrThrow(COL_TOOL_CALL_ID)
        val toolCallsJsonIndex = cursor.getColumnIndexOrThrow(COL_TOOL_CALL_JSON)
        return StoredMemoryMessage(
            session = session,
            messageId = cursor.getString(cursor.getColumnIndexOrThrow(COL_MESSAGE_ID)),
            role = cursor.getString(cursor.getColumnIndexOrThrow(COL_ROLE)),
            text = cursor.getString(cursor.getColumnIndexOrThrow(COL_TEXT)),
            toolCallId = if (cursor.isNull(toolCallIdIndex)) null else cursor.getString(toolCallIdIndex),
            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow(COL_CREATED_AT)),
            toolCalls = decodeToolCalls(
                if (cursor.isNull(toolCallsJsonIndex)) null else cursor.getString(toolCallsJsonIndex),
            ),
        )
    }

    private fun decodeToolCalls(raw: String?): List<ToolCall> {
        if (raw.isNullOrBlank()) return emptyList()
        return json.decodeFromString<List<ToolCall>>(raw)
    }

    companion object {
        const val DATABASE_NAME = "harness-memory.db"
        const val SCHEMA_VERSION = 3

        const val TABLE_MESSAGES = "memory_messages"
        const val TABLE_RECORDS = "memory_records"
        const val COL_SEQUENCE = "sequence"
        const val COL_RECORD_ID = "id"
        const val COL_SESSION_KEY = "session_key"
        const val COL_MESSAGE_ID = "message_id"
        const val COL_ROLE = "role"
        const val COL_TEXT = "message_text"
        const val COL_DEDUP_KEY = "dedup_key"
        const val COL_RECORD_TEXT = "record_text"
        const val COL_TOOL_CALL_ID = "tool_call_id"
        const val COL_TOOL_CALL_JSON = "tool_call_json"
        const val COL_CREATED_AT = "created_at"

        private val json: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private val COLUMNS = arrayOf(
            COL_SEQUENCE,
            COL_SESSION_KEY,
            COL_MESSAGE_ID,
            COL_ROLE,
            COL_TEXT,
            COL_TOOL_CALL_ID,
            COL_TOOL_CALL_JSON,
            COL_CREATED_AT,
        )

        private val MEMORY_COLUMNS = arrayOf(
            COL_RECORD_ID,
            COL_SESSION_KEY,
            COL_DEDUP_KEY,
            COL_RECORD_TEXT,
            COL_CREATED_AT,
        )
    }
}
