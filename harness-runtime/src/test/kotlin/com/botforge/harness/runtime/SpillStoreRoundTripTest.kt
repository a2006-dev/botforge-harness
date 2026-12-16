package com.botforge.harness.runtime

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpillStoreRoundTripTest {

    @Test
    fun spillWritesContentAndSanitizesCallId() = runBlocking<Unit> {
        val directory = File(System.getProperty("java.io.tmpdir"), "harness-spill-test-${System.nanoTime()}")
        try {
            val store = FilesSpillStore(directory)
            val path = store.spill("call/1:bad", "工具输出")
            assertEquals(store.pathFor("call/1:bad"), path)
            assertEquals("call_1_bad.txt", File(path).name)
            assertEquals("工具输出", File(path).readText(Charsets.UTF_8))
            assertTrue(path.endsWith("call_1_bad.txt"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
