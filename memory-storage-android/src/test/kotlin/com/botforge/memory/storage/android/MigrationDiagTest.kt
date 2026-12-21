package com.botforge.memory.storage.android

import android.content.Context
import com.botforge.memory.MemoryCategory
import com.botforge.memory.MemoryRecord
import com.botforge.memory.MemoryScope
import com.botforge.memory.MemoryStatus
import com.botforge.memory.SourceType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class MigrationDiagTest {

    private fun record(id: String, sessionId: String) = MemoryRecord(
        memoryId = id,
        scope = MemoryScope.SESSION,
        scopeId = sessionId,
        category = MemoryCategory.FACT,
        title = "城市",
        content = "上海",
        importance = 0.8,
        confidence = 0.9,
        sourceType = SourceType.EXPLICIT_USER,
        sourceMessageIds = listOf("m1"),
        status = MemoryStatus.ACTIVE,
        version = 1,
        supersedesId = null,
        conflictGroup = null,
        sessionId = sessionId,
        dedupKey = "",
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun diagV1Migration() {
        val context: Context = RuntimeEnvironment.getApplication()
        val dbName = "diag_v1.db"
        context.deleteDatabase(dbName)
        val legacy = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        legacy.execSQL("CREATE TABLE sessions (session_id TEXT PRIMARY KEY, platform TEXT NOT NULL, bot_account_id TEXT NOT NULL, chat_type TEXT NOT NULL, chat_id TEXT NOT NULL, created_at INTEGER NOT NULL, last_active_at INTEGER NOT NULL)")
        legacy.execSQL("CREATE TABLE memories (memory_id TEXT PRIMARY KEY, scope TEXT NOT NULL, scope_id TEXT NOT NULL, session_id TEXT NOT NULL, category TEXT NOT NULL, title TEXT NOT NULL, content TEXT NOT NULL, importance REAL NOT NULL, confidence REAL NOT NULL, source_type TEXT NOT NULL, source_message_ids TEXT NOT NULL, status TEXT NOT NULL, version INTEGER NOT NULL, supersedes_id TEXT, conflict_group TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)")
        legacy.execSQL("INSERT INTO memories VALUES ('old1','SESSION','s1','s1','FACT','城市','北京',0.8,0.9,'EXPLICIT_USER','[\"m1\"]','ACTIVE',1,NULL,NULL,1,1)")
        legacy.version = 1
        legacy.close()
        val dao = AndroidMemoryDao(context, dbName)
        val journal = dao.journalMode()
        val viaDao = dao.getMemory("old1")?.dedupKey
        val probe = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        var rawDedup = "<none>"
        probe.rawQuery("SELECT dedup_key FROM memories WHERE memory_id='old1'", null).use { c ->
            if (c.moveToFirst()) rawDedup = if (c.isNull(0)) "<NULL>" else c.getString(0)
        }
        probe.close()
        dao.close()
        assertEquals("journal=$journal viaDao=$viaDao raw=$rawDedup", "x", "y")
    }

    @Test
    fun diagV3Migration() {
        val context: Context = RuntimeEnvironment.getApplication()
        val dbName = "diag_v3.db"
        context.deleteDatabase(dbName)
        val raw = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        raw.execSQL("CREATE TABLE memories (memory_id TEXT PRIMARY KEY, scope TEXT NOT NULL, scope_id TEXT NOT NULL, session_id TEXT NOT NULL, category TEXT NOT NULL, title TEXT NOT NULL, content TEXT NOT NULL, importance REAL NOT NULL, confidence REAL NOT NULL, source_type TEXT NOT NULL, source_message_ids TEXT NOT NULL, status TEXT NOT NULL, version INTEGER NOT NULL, supersedes_id TEXT, conflict_group TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, dedup_key TEXT NOT NULL DEFAULT '')")
        raw.execSQL("CREATE TABLE sessions (session_id TEXT PRIMARY KEY, platform TEXT NOT NULL, bot_account_id TEXT NOT NULL, chat_type TEXT NOT NULL, chat_id TEXT NOT NULL, created_at INTEGER NOT NULL, last_active_at INTEGER NOT NULL, extraction_watermark INTEGER NOT NULL DEFAULT 0)")
        raw.version = 3
        raw.close()
        val dao = AndroidMemoryDao(context, dbName)
        val sessionId = "qq|bot1|PRIVATE|v3"
        val inserted = dao.insertMemory(record("b1", sessionId).copy(validUntil = 900L, supersededById = "b2"))
        val stored = dao.getMemory("b1")
        val again = dao.getMemory("b1")
        val probe = context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        var rawRow = "<none>"
        probe.rawQuery("SELECT valid_until, superseded_by_id FROM memories WHERE memory_id='b1'", null).use { c ->
            if (c.moveToFirst()) rawRow = "${if (c.isNull(0)) "<NULL>" else c.getString(0)}/${if (c.isNull(1)) "<NULL>" else c.getString(1)}"
        }
        probe.close()
        dao.close()
        assertEquals("inserted=${inserted.validUntil}/${inserted.supersededById} stored=${stored?.validUntil}/${stored?.supersededById} again=${again?.validUntil}/${again?.supersededById} raw=$rawRow", "x", "y")
    }
}
