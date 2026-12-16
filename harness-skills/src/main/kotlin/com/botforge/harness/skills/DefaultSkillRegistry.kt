package com.botforge.harness.skills

import com.botforge.harness.core.Skill
import com.botforge.harness.core.SkillRegistry
import java.util.concurrent.ConcurrentHashMap

class DefaultSkillRegistry : SkillRegistry {

    private val entries = ConcurrentHashMap<String, Skill>()

    override fun register(skill: Skill) {
        entries[skill.id] = skill
    }

    override fun unregister(id: String) {
        entries.remove(id)
    }

    override fun list(): List<Skill> = entries.values.sortedBy { it.id }

    override fun match(text: String): List<Skill> {
        if (text.isEmpty()) return emptyList()
        val lowerText = text.lowercase()
        return entries.values
            .filter { skill -> matches(skill, lowerText) }
            .sortedBy { it.id }
    }

    private fun matches(skill: Skill, lowerText: String): Boolean {
        if (skill.triggers.isEmpty()) {
            return skill.name.isNotEmpty() && lowerText.contains(skill.name.lowercase())
        }
        return skill.triggers.any { trigger -> trigger.isNotEmpty() && lowerText.contains(trigger.lowercase()) }
    }
}
