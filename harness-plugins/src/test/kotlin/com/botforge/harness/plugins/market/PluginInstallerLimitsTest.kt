package com.botforge.harness.plugins.market

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun limitsManifestJson(id: String, version: String): String =
    """{"id":"$id","name":"$id","version":"$version"}"""

private fun limitsZipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
    val buffer = ByteArrayOutputStream()
    val zip = ZipOutputStream(buffer)
    try {
        for (entry in entries) {
            val zipEntry = ZipEntry(entry.first)
            zip.putNextEntry(zipEntry)
            zip.write(entry.second)
            zip.closeEntry()
        }
    } finally {
        zip.close()
    }
    return buffer.toByteArray()
}

private fun limitsDeleteTree(root: Path) {
    if (!Files.exists(root)) return
    val paths = mutableListOf<Path>()
    val stream = Files.walk(root)
    try {
        stream.forEach { paths.add(it) }
    } finally {
        stream.close()
    }
    paths.sortByDescending { it.nameCount }
    paths.forEach { Files.deleteIfExists(it) }
}

private fun limitsSha256(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

class PluginInstallerLimitsTest {

    @Test
    fun installWithMatchingManifestIdCreatesPluginDirectory() {
        val root = Files.createTempDirectory("plugin-installer-limits")
        try {
            val payload = limitsZipBytes(
                listOf(
                    "plugin.json" to limitsManifestJson("alpha", "1.0.0").toByteArray(Charsets.UTF_8),
                )
            )
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { payload })
            val entry = MarketEntry(id = "alpha", version = "1.0.0", url = "alpha.zip", sha256 = limitsSha256(payload))
            val result = installer.install(entry)
            val installed = result as? MarketInstallResult.Installed
                ?: throw IllegalStateException("expected Installed but was $result")
            assertEquals("alpha", installed.id)
            assertEquals("1.0.0", installed.version)
            val dir = root.resolve("alpha")
            assertTrue(Files.isDirectory(dir))
            assertTrue(Files.isRegularFile(dir.resolve("plugin.json")))
            assertEquals(listOf("alpha"), installer.installed())
        } finally {
            limitsDeleteTree(root)
        }
    }

    @Test
    fun installWithMismatchedManifestIdIsRejectedWithoutTargetDirectory() {
        val root = Files.createTempDirectory("plugin-installer-limits")
        try {
            val payload = limitsZipBytes(
                listOf(
                    "plugin.json" to limitsManifestJson("beta", "1.0.0").toByteArray(Charsets.UTF_8),
                )
            )
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { payload })
            val entry = MarketEntry(id = "alpha", version = "1.0.0", url = "alpha.zip", sha256 = limitsSha256(payload))
            val result = installer.install(entry)
            val rejected = result as? MarketInstallResult.Rejected
                ?: throw IllegalStateException("expected Rejected but was $result")
            assertEquals("alpha", rejected.id)
            assertTrue(rejected.reason.isNotBlank())
            assertFalse(Files.exists(root.resolve("alpha")))
            assertFalse(Files.exists(root.resolve("beta")))
            assertTrue(installer.installed().isEmpty())
        } finally {
            limitsDeleteTree(root)
        }
    }

    @Test
    fun installWithMismatchedManifestVersionIsRejected() {
        val root = Files.createTempDirectory("plugin-installer-limits")
        try {
            val payload = limitsZipBytes(
                listOf(
                    "plugin.json" to limitsManifestJson("alpha", "2.0.0").toByteArray(Charsets.UTF_8),
                )
            )
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { payload })
            val entry = MarketEntry(id = "alpha", version = "1.0.0", url = "alpha.zip", sha256 = limitsSha256(payload))
            val result = installer.install(entry)
            val rejected = result as? MarketInstallResult.Rejected
                ?: throw IllegalStateException("expected Rejected but was $result")
            assertEquals("alpha", rejected.id)
            assertFalse(Files.exists(root.resolve("alpha")))
        } finally {
            limitsDeleteTree(root)
        }
    }

    @Test
    fun installRejectsZipWithTooManyEntries() {
        val root = Files.createTempDirectory("plugin-installer-limits")
        try {
            val entries = mutableListOf<Pair<String, ByteArray>>()
            entries.add("plugin.json" to limitsManifestJson("alpha", "1.0.0").toByteArray(Charsets.UTF_8))
            entries.add("a.txt" to "a".toByteArray(Charsets.UTF_8))
            entries.add("b.txt" to "b".toByteArray(Charsets.UTF_8))
            entries.add("c.txt" to "c".toByteArray(Charsets.UTF_8))
            val payload = limitsZipBytes(entries)
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { payload }, maxEntries = 2)
            val entry = MarketEntry(id = "alpha", version = "1.0.0", url = "alpha.zip", sha256 = limitsSha256(payload))
            val result = installer.install(entry)
            val failed = result as? MarketInstallResult.Failed
                ?: throw IllegalStateException("expected Failed but was $result")
            assertEquals("alpha", failed.id)
            assertFalse(Files.exists(root.resolve("alpha")))
            assertTrue(installer.installed().isEmpty())
        } finally {
            limitsDeleteTree(root)
        }
    }

    @Test
    fun installRejectsZipExceedingTotalBytes() {
        val root = Files.createTempDirectory("plugin-installer-limits")
        try {
            val big = ByteArray(8 * 1024) { 7.toByte() }
            val payload = limitsZipBytes(
                listOf(
                    "plugin.json" to limitsManifestJson("alpha", "1.0.0").toByteArray(Charsets.UTF_8),
                    "blob.bin" to big,
                )
            )
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { payload }, maxTotalBytes = 1024L)
            val entry = MarketEntry(id = "alpha", version = "1.0.0", url = "alpha.zip", sha256 = limitsSha256(payload))
            val result = installer.install(entry)
            val failed = result as? MarketInstallResult.Failed
                ?: throw IllegalStateException("expected Failed but was $result")
            assertEquals("alpha", failed.id)
            assertFalse(Files.exists(root.resolve("alpha")))
            assertTrue(installer.installed().isEmpty())
        } finally {
            limitsDeleteTree(root)
        }
    }

    @Test
    fun installRejectsPackageWithoutChecksum() {
        val root = Files.createTempDirectory("plugin-installer-limits")
        try {
            val payload = limitsZipBytes(
                listOf(
                    "plugin.json" to limitsManifestJson("alpha", "1.0.0").toByteArray(Charsets.UTF_8),
                )
            )
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { payload })
            val entry = MarketEntry(id = "alpha", version = "1.0.0", url = "alpha.zip")
            val result = installer.install(entry)
            val rejected = result as? MarketInstallResult.Rejected
                ?: throw IllegalStateException("expected Rejected but was $result")
            assertEquals("alpha", rejected.id)
            assertFalse(Files.exists(root.resolve("alpha")))
        } finally {
            limitsDeleteTree(root)
        }
    }

    @Test
    fun installRejectsPackageWithWrongChecksum() {
        val root = Files.createTempDirectory("plugin-installer-limits")
        try {
            val payload = limitsZipBytes(
                listOf(
                    "plugin.json" to limitsManifestJson("alpha", "1.0.0").toByteArray(Charsets.UTF_8),
                )
            )
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { payload })
            val entry = MarketEntry(
                id = "alpha",
                version = "1.0.0",
                url = "alpha.zip",
                sha256 = "0".repeat(64),
            )
            val result = installer.install(entry)
            val rejected = result as? MarketInstallResult.Rejected
                ?: throw IllegalStateException("expected Rejected but was $result")
            assertEquals("alpha", rejected.id)
            assertFalse(Files.exists(root.resolve("alpha")))
        } finally {
            limitsDeleteTree(root)
        }
    }

    @Test
    fun installRejectsSingleEntryExceedingPerFileLimit() {
        val root = Files.createTempDirectory("plugin-installer-limits")
        try {
            val big = ByteArray(8 * 1024) { 3.toByte() }
            val payload = limitsZipBytes(
                listOf(
                    "plugin.json" to limitsManifestJson("alpha", "1.0.0").toByteArray(Charsets.UTF_8),
                    "blob.bin" to big,
                )
            )
            val installer = PluginInstaller(
                pluginsRoot = root,
                fetcher = { payload },
                maxEntryBytes = 1024L,
            )
            val entry = MarketEntry(id = "alpha", version = "1.0.0", url = "alpha.zip", sha256 = limitsSha256(payload))
            val result = installer.install(entry)
            val failed = result as? MarketInstallResult.Failed
                ?: throw IllegalStateException("expected Failed but was $result")
            assertEquals("alpha", failed.id)
            assertFalse(Files.exists(root.resolve("alpha")))
        } finally {
            limitsDeleteTree(root)
        }
    }
}
