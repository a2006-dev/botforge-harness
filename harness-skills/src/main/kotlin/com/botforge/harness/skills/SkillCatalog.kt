package com.botforge.harness.skills

import com.botforge.harness.core.SkillRegistry

object BuiltinSkills {
    fun registry(loader: SkillDirectoryLoader?): SkillRegistry {
        val registry = DefaultSkillRegistry()
        if (loader != null) {
            runCatching { loader.load() }.getOrNull()?.forEach { skill -> registry.register(skill) }
        }
        return registry
    }
}
