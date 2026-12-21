package com.botforge.memory.storage.android

import android.content.Context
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
class WalModeTest {

    private lateinit var context: Context
    private lateinit var dao: AndroidMemoryDao

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("wal_test.db")
        dao = AndroidMemoryDao(context, "wal_test.db")
    }

    @After
    fun tearDown() {
        dao.close()
        context.deleteDatabase("wal_test.db")
    }

    @Test
    fun writeAheadLoggingAndBusyTimeoutAreEnabled() {
        assertEquals("wal", dao.journalMode())
        assertEquals(5000, dao.busyTimeoutMs())
    }
}
