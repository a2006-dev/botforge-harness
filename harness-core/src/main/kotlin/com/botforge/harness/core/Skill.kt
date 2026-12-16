package com.botforge.harness.core

data class Skill(
    val id: String,
    val name: String,
    val description: String,
    val prompt: String,
    val triggers: Set<String> = emptySet(),
)

interface SkillRegistry {
    fun register(skill: Skill)
    fun unregister(id: String)
    fun list(): List<Skill>
    fun match(text: String): List<Skill>
}
