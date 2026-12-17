package com.botforge.harness.plugins

import java.nio.file.Files
import java.nio.file.Path

class PluginStorage(private val root: Path) {

    fun directoryFor(pluginId: String): Path {
        requireValidSegment(pluginId, "plugin id")
        return root.resolve(pluginId)
    }

    fun read(pluginId: String, name: String): String? {
        val file = resolveFile(pluginId, name)
        if (!Files.isRegularFile(file)) return null
        return Files.readString(file)
    }

    fun write(pluginId: String, name: String, content: String) {
        val file = resolveFile(pluginId, name)
        file.parent?.let { parent -> Files.createDirectories(parent) }
        Files.writeString(file, content)
    }

    private fun resolveFile(pluginId: String, name: String): Path {
        val directory = directoryFor(pluginId)
        requireValidSegment(name, "storage name")
        return directory.resolve(name)
    }

    private fun requireValidSegment(value: String, label: String) {
        require(value.isNotBlank()) { "$label is blank" }
        require(!value.contains('/')) { "$label must not contain a slash: $value" }
        require(!value.contains('\\')) { "$label must not contain a backslash: $value" }
        require(!value.contains("..")) { "$label must not contain '..': $value" }
        require(!value.contains('\u0000')) { "$label must not contain NUL: $value" }
        require(value != ".") { "$label must not be '.'" }
    }
}
