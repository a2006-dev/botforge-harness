package com.botforge.harness.skills

import com.botforge.harness.core.Skill
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DefaultSkillRegistryTest {

    private val deploy = Skill(
        id = "deploy",
        name = "Deploy",
        description = "ship it",
        prompt = "p1",
        triggers = setOf("release", "ship"),
    )

    private val guide = Skill(id = "guide", name = "Style Guide", description = "d", prompt = "p2")

    @Test
    fun registerListMatchAndUnregister() {
        val registry = DefaultSkillRegistry()
        registry.register(deploy)
        registry.register(guide)
        assertEquals(listOf("deploy", "guide"), registry.list().map { it.id })
        assertEquals(listOf("deploy"), registry.match("please RELEASE v2").map { it.id })
        assertEquals(listOf("guide"), registry.match("check the style guide").map { it.id })
        assertTrue(registry.match("").isEmpty())
        assertTrue(registry.match("unrelated text").isEmpty())
        registry.unregister("deploy")
        assertEquals(listOf("guide"), registry.list().map { it.id })
        assertTrue(registry.match("ship it").isEmpty())
    }
}

class SkillDirectoryLoaderTest {

    private fun writeSkill(root: Path, dir: String, content: String) {
        val folder = Files.createDirectories(root.resolve(dir))
        Files.writeString(folder.resolve("skill.md"), content)
    }

    @Test
    fun loadsFrontMatterSkillsAndFallsBackToDirectoryName() {
        val root = Files.createTempDirectory("skills-test")
        try {
            writeSkill(
                root,
                "zeta",
                "---\nid: deploy-guide\nname: Deploy Guide\ndescription: Helps deploy\ntriggers: release, ship\n---\nRun deploy steps.\n",
            )
            writeSkill(root, "alpha", "Plain prompt body\n")
            Files.createDirectories(root.resolve("empty"))
            Files.writeString(root.resolve("notes.md"), "ignored")
            val skills = SkillDirectoryLoader(root).load()
            assertEquals(listOf("alpha", "deploy-guide"), skills.map { it.id })
            val plain = skills[0]
            assertEquals("alpha", plain.name)
            assertEquals("", plain.description)
            assertEquals("Plain prompt body", plain.prompt)
            assertTrue(plain.triggers.isEmpty())
            val loaded = skills[1]
            assertEquals("Deploy Guide", loaded.name)
            assertEquals("Helps deploy", loaded.description)
            assertEquals("Run deploy steps.", loaded.prompt)
            assertEquals(setOf("release", "ship"), loaded.triggers)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun missingRootYieldsNoSkills() {
        val temp = Files.createTempDirectory("skills-missing")
        try {
            assertTrue(SkillDirectoryLoader(temp.resolve("nested")).load().isEmpty())
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
