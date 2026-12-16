package com.botforge.harness.skills

import com.botforge.harness.core.Skill
import java.nio.file.Files
import java.nio.file.Path

class SkillDirectoryLoader(private val root: Path) {

    fun load(): List<Skill> {
        if (!Files.isDirectory(root)) return emptyList()
        val skills = mutableListOf<Skill>()
        Files.newDirectoryStream(root).use { stream ->
            for (entry in stream) {
                if (!Files.isDirectory(entry)) continue
                val file = entry.resolve(FILE_NAME)
                if (!Files.isRegularFile(file)) continue
                val text = runCatching { Files.readString(file) }.getOrNull() ?: continue
                val skill = parse(entry.fileName.toString(), text)
                if (skill != null) skills += skill
            }
        }
        return skills.sortedBy { it.id }
    }

    private fun parse(dirName: String, raw: String): Skill? {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split("\n")
        var meta: Map<String, String>? = null
        var body = text
        if (lines.isNotEmpty() && lines[0] == "---") {
            val closing = (1 until lines.size).firstOrNull { lines[it] == "---" }
            if (closing != null) {
                val parsed = parseFrontMatter(lines.subList(1, closing))
                if (parsed != null) {
                    meta = parsed
                    body = lines.subList(closing + 1, lines.size).joinToString("\n")
                }
            }
        }
        val id = meta?.get("id")?.trim().takeUnless { it.isNullOrBlank() } ?: dirName.trim()
        if (id.isBlank()) return null
        val name = meta?.get("name")?.trim().takeUnless { it.isNullOrBlank() } ?: id
        val description = meta?.get("description")?.trim() ?: ""
        val triggers = meta?.get("triggers")
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
        return Skill(
            id = id,
            name = name,
            description = description,
            prompt = body.trim(),
            triggers = triggers,
        )
    }

    private fun parseFrontMatter(lines: List<String>): Map<String, String>? {
        val meta = mutableMapOf<String, String>()
        for (line in lines) {
            if (line.isBlank()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) return null
            val key = line.substring(0, colon).trim().lowercase()
            if (key.isEmpty()) return null
            val value = line.substring(colon + 1).trim()
            meta[key] = value
        }
        return meta
    }

    private companion object {
        const val FILE_NAME = "skill.md"
    }
}
