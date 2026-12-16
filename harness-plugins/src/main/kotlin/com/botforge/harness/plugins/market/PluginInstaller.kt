package com.botforge.harness.plugins.market

import com.botforge.harness.plugins.PluginDirectoryScanner
import com.botforge.harness.plugins.PluginManifest
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream

class PluginInstaller(
    private val pluginsRoot: Path,
    private val builtinIds: Set<String> = emptySet(),
    private val fetcher: (String) -> ByteArray = MarketIndexClient.defaultFetcher(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    fun install(entry: MarketEntry): MarketInstallResult {
        val id = entry.id
        if (id in builtinIds) return MarketInstallResult.Rejected(id, "内置插件不可覆盖")
        if (!isSafeId(id)) return MarketInstallResult.Rejected(id, "非法插件 id")
        val bytes = try {
            fetcher(entry.url)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return MarketInstallResult.Failed(id, "下载失败: ${describe(error)}")
        }
        if (entry.sha256.isNotBlank() && !entry.sha256.equals(sha256Hex(bytes), ignoreCase = true)) {
            return MarketInstallResult.Rejected(id, "sha256 不匹配")
        }
        val tempDir = pluginsRoot.resolve(".tmp-$id-${clock()}")
        try {
            Files.createDirectories(pluginsRoot)
            deleteRecursively(tempDir)
            Files.createDirectories(tempDir)
            extractZip(bytes, tempDir)
            val manifestFile = findManifest(tempDir)
                ?: return MarketInstallResult.Failed(id, "缺少 ${PluginDirectoryScanner.manifestFileName}")
            val manifest = try {
                PluginManifest.parse(Files.readString(manifestFile))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                return MarketInstallResult.Failed(id, "plugin.json 无效: ${describe(error)}")
            }
            if (manifest.id.isBlank()) {
                return MarketInstallResult.Failed(id, "plugin.json 缺少 id")
            }
            val sourceDir = manifestFile.parent ?: tempDir
            val target = pluginsRoot.resolve(id)
            replaceDirectory(sourceDir, target)
            val version = manifest.version.ifBlank { entry.version }
            return MarketInstallResult.Installed(id, version, target.toString())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return MarketInstallResult.Failed(id, "安装失败: ${describe(error)}")
        } finally {
            runCatching { deleteRecursively(tempDir) }
        }
    }

    fun uninstall(id: String, keepConfig: Boolean = false): Boolean {
        if (id in builtinIds) return false
        if (!isSafeId(id)) return false
        val dir = pluginsRoot.resolve(id)
        if (!Files.isDirectory(dir)) return false
        val configFile = dir.resolve(configFileName)
        val config = if (keepConfig && Files.isRegularFile(configFile)) {
            runCatching { Files.readAllBytes(configFile) }.getOrNull()
        } else {
            null
        }
        try {
            deleteRecursively(dir)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return false
        }
        if (keepConfig) {
            runCatching {
                Files.createDirectories(dir)
                if (config != null) Files.write(dir.resolve(configFileName), config)
            }
        }
        return true
    }

    fun installed(): List<String> {
        if (!Files.isDirectory(pluginsRoot)) return emptyList()
        val names = mutableListOf<String>()
        Files.newDirectoryStream(pluginsRoot).use { stream ->
            for (dir in stream) {
                val name = dir.fileName.toString()
                if (name.startsWith(".")) continue
                if (!Files.isDirectory(dir)) continue
                if (Files.isRegularFile(dir.resolve(PluginDirectoryScanner.manifestFileName))) names += name
            }
        }
        return names.sorted()
    }

    private fun isSafeId(id: String): Boolean {
        if (id.isBlank()) return false
        if (id == "." || id == "..") return false
        if (id.contains('/') || id.contains('\\') || id.contains("..")) return false
        if (id.contains('\u0000')) return false
        return true
    }

    private fun extractZip(bytes: ByteArray, tempDir: Path) {
        val root = tempDir.toAbsolutePath().normalize()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val dest = root.resolve(entry.name).normalize()
                if (!dest.startsWith(root)) throw IOException("zip 包含非法路径: ${entry.name}")
                if (entry.isDirectory) {
                    Files.createDirectories(dest)
                } else {
                    dest.parent?.let { Files.createDirectories(it) }
                    Files.copy(zip, dest, StandardCopyOption.REPLACE_EXISTING)
                }
                zip.closeEntry()
            }
        }
    }

    private fun findManifest(dir: Path): Path? {
        val rootManifest = dir.resolve(PluginDirectoryScanner.manifestFileName)
        if (Files.isRegularFile(rootManifest)) return rootManifest
        val topLevel = mutableListOf<Path>()
        Files.newDirectoryStream(dir).use { stream ->
            for (path in stream) {
                if (Files.isDirectory(path)) topLevel += path
            }
        }
        if (topLevel.size != 1) return null
        val nested = topLevel[0].resolve(PluginDirectoryScanner.manifestFileName)
        return if (Files.isRegularFile(nested)) nested else null
    }

    private fun replaceDirectory(source: Path, target: Path) {
        target.parent?.let { Files.createDirectories(it) }
        val existingConfig = if (Files.isRegularFile(target.resolve(configFileName))) {
            runCatching { Files.readAllBytes(target.resolve(configFileName)) }.getOrNull()
        } else {
            null
        }
        var backup: Path? = null
        if (Files.exists(target)) {
            val backupPath = target.resolveSibling(".bak-${target.fileName}-${clock()}")
            deleteRecursively(backupPath)
            movePath(target, backupPath)
            backup = backupPath
        }
        try {
            movePath(source, target)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (backup != null && Files.exists(backup) && !Files.exists(target)) {
                runCatching { movePath(backup, target) }
            }
            throw error
        }
        if (existingConfig != null) {
            runCatching { Files.write(target.resolve(configFileName), existingConfig) }
        }
        if (backup != null) runCatching { deleteRecursively(backup) }
    }

    private fun movePath(from: Path, to: Path) {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
        } catch (error: AtomicMoveNotSupportedException) {
            Files.move(from, to)
        }
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        val paths = mutableListOf<Path>()
        Files.walk(path).use { stream -> stream.forEach { paths += it } }
        paths.sortByDescending { it.nameCount }
        paths.forEach { Files.deleteIfExists(it) }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    private fun describe(error: Throwable): String =
        error.message ?: error.javaClass.simpleName

    companion object {
        const val configFileName: String = "config.json"
    }
}
