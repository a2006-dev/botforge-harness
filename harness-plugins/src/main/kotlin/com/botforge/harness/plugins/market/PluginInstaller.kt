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
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException

class PluginInstaller(
    private val pluginsRoot: Path,
    private val builtinIds: Set<String> = emptySet(),
    private val fetcher: (String) -> ByteArray = MarketIndexClient.defaultFetcher(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
    private val requireChecksum: Boolean = true,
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
        if (requireChecksum && entry.sha256.isBlank()) {
            return MarketInstallResult.Rejected(id, "缺少 sha256 校验值")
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
            rejectSymbolicLinks(tempDir)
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
            if (manifest.id != id) {
                return MarketInstallResult.Rejected(id, "插件 id 不匹配: 期望 $id, 实际 ${manifest.id}")
            }
            if (manifest.version.isNotBlank() && entry.version.isNotBlank() && manifest.version != entry.version) {
                return MarketInstallResult.Rejected(id, "插件版本不匹配: 期望 ${entry.version}, 实际 ${manifest.version}")
            }
            replaceDirectory(sourceDir, target)
            val version = manifest.version.ifBlank { entry.version }
            return MarketInstallResult.Installed(id, version, target.toString())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return MarketInstallResult.Failed(id, "安装失败: ${describe(error)}")
        } finally {
            try {
                deleteRecursively(tempDir)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }

    fun uninstall(id: String, keepConfig: Boolean = false): Boolean {
        if (id in builtinIds) return false
        if (!isSafeId(id)) return false
        val dir = pluginsRoot.resolve(id)
        if (!Files.isDirectory(dir)) return false
        val configFile = dir.resolve(configFileName)
        val config = if (keepConfig && Files.isRegularFile(configFile)) {
            try {
                Files.readAllBytes(configFile)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        try {
            deleteRecursively(dir)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return false
        }
        if (keepConfig) {
            try {
                Files.createDirectories(dir)
                if (config != null) Files.write(dir.resolve(configFileName), config)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
        return true
    }

    fun installed(): List<String> {
        if (!Files.isDirectory(pluginsRoot)) return emptyList()
        val names = mutableListOf<String>()
        val stream = Files.newDirectoryStream(pluginsRoot)
        try {
            for (dir in stream) {
                val name = dir.fileName.toString()
                if (name.startsWith(".")) continue
                if (!Files.isDirectory(dir)) continue
                if (Files.isRegularFile(dir.resolve(PluginDirectoryScanner.manifestFileName))) names.add(name)
            }
        } finally {
            stream.close()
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
        val seen = HashSet<String>()
        var entryCount = 0
        var totalBytes = 0L
        val zip = ZipInputStream(ByteArrayInputStream(bytes))
        try {
            var entry = zip.nextEntry
            while (entry != null) {
                entryCount += 1
                if (entryCount > maxEntries) throw IOException("zip 条目数量超出限制: $maxEntries")
                val name = entry.name
                if (name.isBlank()) throw IOException("zip 包含非法路径: $name")
                val dest = root.resolve(name).normalize()
                if (!dest.startsWith(root)) throw IOException("zip 包含非法路径: $name")
                val key = root.relativize(dest).toString()
                if (!seen.add(key)) throw IOException("zip 包含重复条目: $name")
                if (entry.isDirectory) {
                    Files.createDirectories(dest)
                } else {
                    if (entry.size > maxEntryBytes) {
                        throw IOException("单个文件解压大小超出限制: $maxEntryBytes")
                    }
                    dest.parent?.let { Files.createDirectories(it) }
                    val buffer = ByteArray(copyBufferSize)
                    var entryBytes = 0L
                    val out = Files.newOutputStream(dest)
                    try {
                        while (true) {
                            val read = zip.read(buffer)
                            if (read < 0) break
                            entryBytes += read
                            totalBytes += read
                            if (entryBytes > maxEntryBytes) {
                                throw IOException("单个文件解压大小超出限制: $maxEntryBytes")
                            }
                            if (totalBytes > maxTotalBytes) {
                                throw IOException("zip 解压大小超出限制: $maxTotalBytes")
                            }
                            out.write(buffer, 0, read)
                        }
                    } finally {
                        out.close()
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        } finally {
            zip.close()
        }
    }

    private fun rejectSymbolicLinks(root: Path) {
        val paths = mutableListOf<Path>()
        val stream = Files.walk(root)
        try {
            stream.forEach { paths.add(it) }
        } finally {
            stream.close()
        }
        paths.forEach { path ->
            if (Files.isSymbolicLink(path)) {
                throw IOException("zip 包含符号链接条目: " + root.relativize(path).toString())
            }
        }
    }

    private fun findManifest(dir: Path): Path? {
        val rootManifest = dir.resolve(PluginDirectoryScanner.manifestFileName)
        if (Files.isRegularFile(rootManifest)) return rootManifest
        val topLevel = mutableListOf<Path>()
        val stream = Files.newDirectoryStream(dir)
        try {
            for (path in stream) {
                if (Files.isDirectory(path)) topLevel.add(path)
            }
        } finally {
            stream.close()
        }
        if (topLevel.size != 1) return null
        val nested = topLevel[0].resolve(PluginDirectoryScanner.manifestFileName)
        return if (Files.isRegularFile(nested)) nested else null
    }

    private fun replaceDirectory(source: Path, target: Path) {
        target.parent?.let { Files.createDirectories(it) }
        val configTarget = target.resolve(configFileName)
        val existingConfig = if (Files.isRegularFile(configTarget)) {
            try {
                Files.readAllBytes(configTarget)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val backup: Path? = if (Files.exists(target)) {
            val path = target.resolveSibling(".bak-${target.fileName}-${clock()}")
            deleteRecursively(path)
            movePath(target, path)
            path
        } else {
            null
        }
        try {
            movePath(source, target)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (backup != null && Files.exists(backup) && !Files.exists(target)) {
                try {
                    movePath(backup, target)
                } catch (restore: CancellationException) {
                    throw restore
                } catch (_: Exception) {
                }
            }
            throw error
        }
        if (existingConfig != null) {
            try {
                Files.write(configTarget, existingConfig)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
        if (backup != null) {
            try {
                deleteRecursively(backup)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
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
        val stream = Files.walk(path)
        try {
            stream.forEach { paths.add(it) }
        } finally {
            stream.close()
        }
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
        const val DEFAULT_MAX_ENTRIES: Int = 2048
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 32L * 1024 * 1024
        const val DEFAULT_MAX_ENTRY_BYTES: Long = 8L * 1024 * 1024
        private const val copyBufferSize: Int = 8 * 1024
    }
}
