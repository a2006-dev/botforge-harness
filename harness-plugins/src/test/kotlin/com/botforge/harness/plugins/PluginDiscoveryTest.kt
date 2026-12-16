package com.botforge.harness.plugins

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class PluginDiscoveryTest {

    private fun writeManifest(dir: Path, text: String) {
        Files.createDirectories(dir)
        Files.writeString(dir.resolve(PluginDirectoryScanner.manifestFileName), text)
    }

    private fun pluginFor(pluginManifest: PluginManifest): Plugin = object : Plugin {
        override val id: String = pluginManifest.id
        override val manifest: PluginManifest = pluginManifest
        override fun onEnable(ctx: PluginContext) {}
        override fun onDisable(ctx: PluginContext) {}
    }

    @Test
    fun scannerSeparatesLoadedAndSkippedDirectories() {
        val root = Files.createTempDirectory("plugin-scan")
        try {
            writeManifest(root.resolve("01-good"), """{"id":"alpha","name":"Alpha"}""")
            writeManifest(root.resolve("02-bad"), "{not json")
            Files.createDirectories(root.resolve("03-nomanifest"))
            val results = PluginDirectoryScanner.scanWithIssues(root)
            val loaded = results.filterIsInstance<PluginScanResult.Loaded>()
            val skipped = results.filterIsInstance<PluginScanResult.Skipped>()
            assertEquals(3, results.size)
            assertEquals(listOf("alpha"), loaded.map { it.candidate.manifest.id })
            assertEquals("01-good", loaded[0].candidate.directory.toFile().name)
            assertEquals(listOf("02-bad", "03-nomanifest"), skipped.map { Path.of(it.directory).toFile().name })
            assertEquals(listOf("invalid plugin.json", "plugin.json not found"), skipped.map { it.reason })
            assertEquals(listOf("alpha"), PluginDirectoryScanner.scan(root).map { it.manifest.id })
            assertTrue(PluginDirectoryScanner.scanWithIssues(root.resolve("absent")).isEmpty())
            writeManifest(root.resolve("blank"), """{"id":"  "}""")
            val blank = PluginDirectoryScanner.scanDirectory(root.resolve("blank")) as PluginScanResult.Skipped
            assertEquals("manifest id is blank", blank.reason)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun managerStartsEmptyAndLoadAllReportsDisabledPlugins() = runBlocking {
        val root = Files.createTempDirectory("plugin-manager")
        try {
            val empty = DefaultPluginManager(pluginsRoot = root)
            assertTrue(empty.list().isEmpty())
            assertEquals(false, empty.enable("absent"))
            empty.disable("absent")
            empty.reload("absent")
            assertNull(empty.context("absent"))
            writeManifest(root.resolve("alpha"), """{"id":"alpha","version":"1.0.0"}""")
            writeManifest(root.resolve("beta"), "{oops")
            val manager = DefaultPluginManager(pluginsRoot = root)
            manager.loadAll()
            val alpha = manager.list().single()
            assertEquals("1.0.0", alpha.manifest.version)
            assertEquals(PluginState.DISABLED, alpha.state)
            assertTrue(alpha.available)
            assertNull(alpha.lastError)
            assertEquals(false, manager.enable("alpha"))
            val after = manager.list().single()
            assertEquals(false, after.available)
            assertEquals("no compiled plugin implementation for id 'alpha'", after.lastError)
            assertEquals("invalid plugin.json", manager.scanIssues().single().reason)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun managerEnableDisableReloadTransitions() = runBlocking {
        val root = Files.createTempDirectory("plugin-manager")
        try {
            writeManifest(root.resolve("gamma"), """{"id":"gamma","enabled":true}""")
            val manager = DefaultPluginManager(
                pluginsRoot = root,
                registryFactory = { manifest, _ -> pluginFor(manifest) },
            )
            manager.loadAll()
            assertEquals(PluginState.ENABLED, manager.list().single().state)
            assertTrue(manager.context("gamma") != null)
            manager.disable("gamma")
            assertEquals(PluginState.DISABLED, manager.list().single().state)
            assertNull(manager.context("gamma"))
            manager.reload("gamma")
            assertEquals(PluginState.ENABLED, manager.list().single().state)
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
