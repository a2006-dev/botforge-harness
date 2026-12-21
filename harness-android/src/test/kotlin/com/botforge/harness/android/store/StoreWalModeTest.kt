package com.botforge.harness.android.store

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class StoreWalModeTest {

    private lateinit var context: Context
    private val helpers = ArrayList<SQLiteOpenHelper>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(RUN_DB)
        context.deleteDatabase(LEDGER_DB)
        context.deleteDatabase(APPROVAL_DB)
    }

    @After
    fun tearDown() {
        helpers.forEach { it.close() }
        helpers.clear()
        context.deleteDatabase(RUN_DB)
        context.deleteDatabase(LEDGER_DB)
        context.deleteDatabase(APPROVAL_DB)
    }

    @Test
    fun runStoreUsesWalAndBusyTimeout() {
        assertWalAndTimeout(RunStoreSqlite(context, RUN_DB))
    }

    @Test
    fun toolLedgerUsesWalAndBusyTimeout() {
        assertWalAndTimeout(ToolLedgerSqlite(context, LEDGER_DB))
    }

    @Test
    fun approvalStoreUsesWalAndBusyTimeout() {
        assertWalAndTimeout(ApprovalStoreSqlite(context, APPROVAL_DB))
    }

    private fun assertWalAndTimeout(helper: SQLiteOpenHelper) {
        helpers.add(helper)
        val db = helper.writableDatabase
        assertEquals("wal", pragmaString(db, "PRAGMA journal_mode"))
        assertEquals(5000, pragmaInt(db, "PRAGMA busy_timeout"))
    }

    private fun pragmaString(db: SQLiteDatabase, sql: String): String =
        db.rawQuery(sql, null).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }

    private fun pragmaInt(db: SQLiteDatabase, sql: String): Int =
        db.rawQuery(sql, null).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    companion object {
        private const val RUN_DB = "wal_run_test.db"
        private const val LEDGER_DB = "wal_ledger_test.db"
        private const val APPROVAL_DB = "wal_approval_test.db"
    }
}
