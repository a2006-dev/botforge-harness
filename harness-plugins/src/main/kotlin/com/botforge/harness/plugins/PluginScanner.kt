package com.botforge.harness.plugins

import java.nio.file.Files
import java.nio.file.Path

object PluginDirectoryScanner {

    const val manifestFileName: String = "plugin.json"

    fun scan(root: Path): List<PluginCandidate> =
        scanWithIssues(root).mapNotNull { (it as? PluginScanResult.Loaded)?.candidate }

    fun scanWithIssues(root: Path): List<PluginScanResult> {
        if (!Files.isDirectory(root)) return emptyList()
        val results = mutableListOf<PluginScanResult>()
        Files.newDirectoryStream(root).use { stream ->
            stream.filter { Files.isDirectory(it) }.sortedBy { it.fileName.toString() }.forEach { dir ->
                results += scanDirectory(dir)
            }
        }
        return results
    }

    fun scanDirectory(directory: Path): PluginScanResult {
        val manifestPath = directory.resolve(manifestFileName)
        if (!Files.isRegularFile(manifestPath)) {
            return skipped(directory, manifestPath, "$manifestFileName not found")
        }
        val text = runCatching { Files.readString(manifestPath) }.getOrElse { error ->
            return skipped(directory, manifestPath, "cannot read $manifestFileName: ${describe(error)}")
        }
        val manifest = try {
            PluginManifest.parse(text)
        } catch (error: Throwable) {
            return skipped(directory, manifestPath, "invalid $manifestFileName")
        }
        if (manifest.id.isBlank()) {
            return skipped(directory, manifestPath, "manifest id is blank")
        }
        return PluginScanResult.Loaded(
            PluginCandidate(
                manifest = manifest,
                directory = directory,
                manifestPath = manifestPath,
            )
        )
    }

    private fun skipped(directory: Path, manifestPath: Path, reason: String): PluginScanResult.Skipped =
        PluginScanResult.Skipped(
            PluginScanIssue(
                directory = directory.toString(),
                manifestPath = manifestPath.toString(),
                reason = reason,
            )
        )

    private fun describe(error: Throwable): String =
        error.message ?: error.javaClass.simpleName
}

sealed interface PluginScanResult {
    val directory: String
    val manifestPath: String

    data class Loaded(val candidate: PluginCandidate) : PluginScanResult {
        override val directory: String get() = candidate.directory.toString()
        override val manifestPath: String get() = candidate.manifestPath.toString()
    }

    data class Skipped(val issue: PluginScanIssue) : PluginScanResult {
        override val directory: String get() = issue.directory
        override val manifestPath: String get() = issue.manifestPath ?: ""
        val reason: String get() = issue.reason
    }
}

data class PluginCandidate(
    val manifest: PluginManifest,
    val directory: Path,
    val manifestPath: Path,
)
