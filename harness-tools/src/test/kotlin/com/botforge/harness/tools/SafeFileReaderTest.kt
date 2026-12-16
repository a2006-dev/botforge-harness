package com.botforge.harness.tools

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SafeFileReaderTest {

    private fun withSandbox(block: (File) -> Unit) {
        val base = Files.createTempDirectory("safe-file-reader").toFile()
        try {
            block(base)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun readsFileInsideBaseDirAndReportsMissingAndDirectoryPaths() = withSandbox { base ->
        val nested = File(base, "sub/dir").apply { mkdirs() }
        File(nested, "a.txt").writeText("hello 世界", Charsets.UTF_8)
        val reader = SafeFileReader(base)
        assertEquals(SafeFileReader.Result.Content("hello 世界"), reader.read("sub/dir/a.txt"))
        assertTrue(reader.read("absent.txt") is SafeFileReader.Result.Missing)
        assertTrue(reader.read("sub") is SafeFileReader.Result.Invalid)
    }

    @Test
    fun rejectsBlankAndNullBytePaths() = withSandbox { base ->
        val reader = SafeFileReader(base)
        assertTrue(reader.read("  ") is SafeFileReader.Result.Invalid)
        assertTrue(reader.read("a\u0000b") is SafeFileReader.Result.Invalid)
    }

    @Test
    fun rejectsTraversalOutOfBaseDir() = withSandbox { base ->
        val outside = File(base.parentFile, "outside-${base.name}.txt")
        outside.writeText("secret")
        File(base, "sub").mkdirs()
        try {
            val reader = SafeFileReader(base)
            assertTrue(reader.read("../${outside.name}") is SafeFileReader.Result.Invalid)
            assertTrue(reader.read("sub/../../${outside.name}") is SafeFileReader.Result.Invalid)
        } finally {
            outside.delete()
        }
    }

    @Test
    fun absolutePathOutsideBaseDirNeverYieldsContent() = withSandbox { base ->
        val outside = File(base.parentFile, "abs-${base.name}.txt")
        outside.writeText("secret")
        try {
            assertTrue(SafeFileReader(base).read(outside.absolutePath) !is SafeFileReader.Result.Content)
        } finally {
            outside.delete()
        }
    }
}
