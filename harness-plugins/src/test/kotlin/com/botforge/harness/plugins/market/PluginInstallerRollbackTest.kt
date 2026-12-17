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

private fun rollbackManifestJson(id: String, version: String): String =
    """{"id":"$id","name":"$id","version":"$version"}"""

private fun rollbackZipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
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

private fun rollbackDeleteTree(root: Path) {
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

private fun rollbackSha256(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

class PluginInstallerRollbackTest {

    @Test
    fun failedInstallWithMismatchedManifestIdKeepsInstalledPluginUnchanged() {
        val root = Files.createTempDirectory("plugin-installer-rollback")
        try {
            val firstManifest = rollbackManifestJson("alpha", "1.0.0")
            val firstConfig = """{"token":"keep-me"}"""
            val firstPayload = rollbackZipBytes(
                listOf(
                    "plugin.json" to firstManifest.toByteArray(Charsets.UTF_8),
                    PluginInstaller.configFileName to firstConfig.toByteArray(Charsets.UTF_8),
                ),
            )
            val secondPayload = rollbackZipBytes(
                listOf(
                    "plugin.json" to rollbackManifestJson("beta", "1.0.0").toByteArray(Charsets.UTF_8),
                ),
            )
            val payloads = mapOf(
                "alpha-1.zip" to firstPayload,
                "alpha-2.zip" to secondPayload,
            )
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { url -> payloads.getValue(url) })
            val first = installer.install(
                MarketEntry(
                    id = "alpha",
                    version = "1.0.0",
                    url = "alpha-1.zip",
                    sha256 = rollbackSha256(firstPayload),
                ),
            )
            val installed = first as? MarketInstallResult.Installed
                ?: throw IllegalStateException("expected Installed but was $first")
            assertEquals("alpha", installed.id)
            val dir = root.resolve("alpha")
            val manifestBefore = Files.readString(dir.resolve("plugin.json"))
            val configBefore = Files.readString(dir.resolve(PluginInstaller.configFileName))
            assertEquals(firstManifest, manifestBefore)
            assertEquals(firstConfig, configBefore)
            val second = installer.install(
                MarketEntry(
                    id = "alpha",
                    version = "1.0.0",
                    url = "alpha-2.zip",
                    sha256 = rollbackSha256(secondPayload),
                ),
            )
            val rejected = second as? MarketInstallResult.Rejected
                ?: throw IllegalStateException("expected Rejected but was $second")
            assertEquals("alpha", rejected.id)
            assertTrue(rejected.reason.isNotBlank())
            assertEquals(manifestBefore, Files.readString(dir.resolve("plugin.json")))
            assertEquals(configBefore, Files.readString(dir.resolve(PluginInstaller.configFileName)))
            assertFalse(Files.exists(root.resolve("beta")))
            assertEquals(listOf("alpha"), installer.installed())
        } finally {
            rollbackDeleteTree(root)
        }
    }

    @Test
    fun failedInstallExceedingMaxEntriesKeepsInstalledPluginUnchanged() {
        val root = Files.createTempDirectory("plugin-installer-rollback")
        try {
            val firstManifest = rollbackManifestJson("alpha", "1.0.0")
            val firstConfig = """{"token":"keep-me"}"""
            val firstPayload = rollbackZipBytes(
                listOf(
                    "plugin.json" to firstManifest.toByteArray(Charsets.UTF_8),
                    PluginInstaller.configFileName to firstConfig.toByteArray(Charsets.UTF_8),
                ),
            )
            val secondPayload = rollbackZipBytes(
                listOf(
                    "plugin.json" to rollbackManifestJson("alpha", "1.1.0").toByteArray(Charsets.UTF_8),
                    "a.txt" to "a".toByteArray(Charsets.UTF_8),
                    "b.txt" to "b".toByteArray(Charsets.UTF_8),
                    "c.txt" to "c".toByteArray(Charsets.UTF_8),
                ),
            )
            val payloads = mapOf(
                "alpha-1.zip" to firstPayload,
                "alpha-2.zip" to secondPayload,
            )
            val installer = PluginInstaller(
                pluginsRoot = root,
                fetcher = { url -> payloads.getValue(url) },
                maxEntries = 3,
            )
            val first = installer.install(
                MarketEntry(
                    id = "alpha",
                    version = "1.0.0",
                    url = "alpha-1.zip",
                    sha256 = rollbackSha256(firstPayload),
                ),
            )
            val installed = first as? MarketInstallResult.Installed
                ?: throw IllegalStateException("expected Installed but was $first")
            assertEquals("alpha", installed.id)
            val dir = root.resolve("alpha")
            val manifestBefore = Files.readString(dir.resolve("plugin.json"))
            val configBefore = Files.readString(dir.resolve(PluginInstaller.configFileName))
            assertEquals(firstManifest, manifestBefore)
            assertEquals(firstConfig, configBefore)
            val second = installer.install(
                MarketEntry(
                    id = "alpha",
                    version = "1.1.0",
                    url = "alpha-2.zip",
                    sha256 = rollbackSha256(secondPayload),
                ),
            )
            val failed = second as? MarketInstallResult.Failed
                ?: throw IllegalStateException("expected Failed but was $second")
            assertEquals("alpha", failed.id)
            assertTrue(failed.reason.isNotBlank())
            assertEquals(manifestBefore, Files.readString(dir.resolve("plugin.json")))
            assertEquals(configBefore, Files.readString(dir.resolve(PluginInstaller.configFileName)))
            assertFalse(Files.exists(dir.resolve("a.txt")))
            assertEquals(listOf("alpha"), installer.installed())
        } finally {
            rollbackDeleteTree(root)
        }
    }

    @Test
    fun successfulReinstallPreservesConfigAndUpdatesManifest() {
        val root = Files.createTempDirectory("plugin-installer-rollback")
        try {
            val firstManifest = rollbackManifestJson("alpha", "1.0.0")
            val firstConfig = """{"token":"keep-me"}"""
            val secondManifest = rollbackManifestJson("alpha", "2.0.0")
            val firstPayload = rollbackZipBytes(
                listOf(
                    "plugin.json" to firstManifest.toByteArray(Charsets.UTF_8),
                    PluginInstaller.configFileName to firstConfig.toByteArray(Charsets.UTF_8),
                ),
            )
            val secondPayload = rollbackZipBytes(
                listOf(
                    "plugin.json" to secondManifest.toByteArray(Charsets.UTF_8),
                ),
            )
            val payloads = mapOf(
                "alpha-1.zip" to firstPayload,
                "alpha-2.zip" to secondPayload,
            )
            val installer = PluginInstaller(pluginsRoot = root, fetcher = { url -> payloads.getValue(url) })
            val first = installer.install(
                MarketEntry(
                    id = "alpha",
                    version = "1.0.0",
                    url = "alpha-1.zip",
                    sha256 = rollbackSha256(firstPayload),
                ),
            )
            val installed = first as? MarketInstallResult.Installed
                ?: throw IllegalStateException("expected Installed but was $first")
            assertEquals("1.0.0", installed.version)
            val dir = root.resolve("alpha")
            assertEquals(firstConfig, Files.readString(dir.resolve(PluginInstaller.configFileName)))
            val second = installer.install(
                MarketEntry(
                    id = "alpha",
                    version = "2.0.0",
                    url = "alpha-2.zip",
                    sha256 = rollbackSha256(secondPayload),
                ),
            )
            val upgraded = second as? MarketInstallResult.Installed
                ?: throw IllegalStateException("expected Installed but was $second")
            assertEquals("alpha", upgraded.id)
            assertEquals("2.0.0", upgraded.version)
            assertEquals(secondManifest, Files.readString(dir.resolve("plugin.json")))
            assertEquals(firstConfig, Files.readString(dir.resolve(PluginInstaller.configFileName)))
            assertEquals(listOf("alpha"), installer.installed())
        } finally {
            rollbackDeleteTree(root)
        }
    }
}
