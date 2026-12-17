package com.botforge.harness.plugins

import com.botforge.harness.core.ChatType
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.Skill
import com.botforge.harness.core.SkillRegistry
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class DeclarativePluginTest {

    private class DeclarativeTestToolRegistry : ToolRegistry {
        private val specs = LinkedHashMap<String, ToolSpec>()
        private val executors = LinkedHashMap<String, ToolExecutor>()

        override fun register(spec: ToolSpec, executor: ToolExecutor) {
            specs[spec.name] = spec
            executors[spec.name] = executor
        }

        override fun unregister(name: String) {
            specs.remove(name)
            executors.remove(name)
        }

        override fun get(name: String): ToolExecutor? = executors[name]

        override fun list(): List<ToolSpec> = specs.values.toList()
    }

    private class DeclarativeTestSkillRegistry : SkillRegistry {
        private val skills = LinkedHashMap<String, Skill>()

        override fun register(skill: Skill) {
            skills[skill.id] = skill
        }

        override fun unregister(id: String) {
            skills.remove(id)
        }

        override fun list(): List<Skill> = skills.values.toList()

        override fun match(text: String): List<Skill> =
            skills.values.filter { skill -> skill.triggers.any { text.contains(it, ignoreCase = true) } }
    }

    private fun declarativeWriteManifest(dir: Path, text: String) {
        Files.createDirectories(dir)
        Files.writeString(dir.resolve(PluginDirectoryScanner.manifestFileName), text)
    }

    private fun declarativeCall(): ToolCall = ToolCall(
        callId = "call-1",
        name = "greet.hello",
        arguments = JsonObject(mapOf("who" to JsonPrimitive("world"), "count" to JsonPrimitive(2))),
    )

    private fun declarativeToolContext(): ToolContext = ToolContext(
        session = SessionKey(
            platform = "test",
            botAccountId = "bot",
            chatType = ChatType.PRIVATE,
            chatId = "chat-1",
        ),
        runId = "run-1",
        caller = UserIdentity(userId = "user-1", displayName = "Tester"),
    )

    private val declarativeManifestJson: String = """{"id":"greeter","name":"Greeter","version":"1.0.0","enabled":true,"declarativeTools":[{"name":"greet.hello","description":"render a greeting","parameters":{"type":"object","properties":{"who":{"type":"string"},"count":{"type":"integer"}},"required":["who"]},"template":"hello ${'$'}{who} x${'$'}{count}","effect":"READ"}]}"""

    private val declarativeSkillManifestJson: String = """{"id":"greeter","name":"Greeter","version":"1.0.0","enabled":true,"declarativeTools":[{"name":"greet.hello","template":"hi"}],"declarativeSkills":[{"id":"greeter-guide","name":"Greeter Guide","description":"how to greet","prompt":"use greet.hello with who","triggers":["greet","greeting"]}]}"""

    @Test
    fun declarativeManifestResolvesToNonNullPlugin() {
        val manifest = PluginManifest.parse(declarativeManifestJson)
        assertEquals("greeter", manifest.id)
        val plugin = assertNotNull(CompiledPluginRegistry.create(manifest, null))
        assertEquals("greeter", plugin.id)
        assertTrue(plugin is DeclarativePlugin)
    }

    @Test
    fun enablingDeclarativePluginRegistersDeclaredToolAndRendersTemplate() = runBlocking {
        val root = Files.createTempDirectory("declarative-plugin")
        try {
            declarativeWriteManifest(root.resolve("greeter"), declarativeManifestJson)
            val toolRegistry = DeclarativeTestToolRegistry()
            val skillRegistry = DeclarativeTestSkillRegistry()
            val manager = DefaultPluginManager(
                pluginsRoot = root,
                environment = PluginEnvironment(
                    toolRegistry = toolRegistry,
                    skillRegistry = skillRegistry,
                    services = mapOf(BuiltinServices.EVENT_BUS to EventBusService()),
                ),
                registryFactory = CompiledPluginRegistry.default(),
            )
            manager.loadAll()
            val info = manager.list().single()
            assertEquals(PluginState.ENABLED, info.state)
            assertNull(info.lastError)
            assertEquals(listOf("greet.hello"), toolRegistry.list().map { it.name })
            val executor = assertNotNull(toolRegistry.get("greet.hello"))
            assertEquals("render a greeting", executor.spec.description)
            assertEquals(setOf("who", "count"), executor.spec.parameters.properties.keys)
            assertEquals(setOf("who"), executor.spec.parameters.required)
            val result = executor.execute(declarativeCall(), declarativeToolContext()).first()
            val success = assertIs<ToolResult.Success>(result)
            assertEquals("call-1", success.callId)
            assertEquals("hello world x2", success.content)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun blankTemplateRendersRawTemplate() {
        assertEquals("", DeclarativePlugin.render("", declarativeCall()))
    }

    @Test
    fun manifestWithoutDeclarativeToolsAndNonEchoIdResolvesToNull() {
        val manifest = PluginManifest.parse("""{"id":"greeter","name":"Greeter","enabled":true}""")
        assertTrue(manifest.declarativeTools.isEmpty())
        assertNull(CompiledPluginRegistry.create(manifest, null))
    }

    @Test
    fun manifestParsesWithAndWithoutDeclarativeTools() {
        val withField = PluginManifest.parse(declarativeManifestJson)
        assertEquals(1, withField.declarativeTools.size)
        val declaration = withField.declarativeTools.single()
        assertEquals("greet.hello", declaration.name)
        assertEquals("render a greeting", declaration.description)
        assertEquals("READ", declaration.effect)
        assertEquals("hello ${'$'}{who} x${'$'}{count}", declaration.template)
        assertEquals("object", declaration.parameters["type"]?.let { (it as JsonPrimitive).content })
        val withoutField = PluginManifest.parse("""{"id":"greeter","name":"Greeter"}""")
        assertEquals("greeter", withoutField.id)
        assertTrue(withoutField.declarativeTools.isEmpty())
        val defaults = PluginManifest.parse("""{"id":"greeter","declarativeTools":[{"name":"greet.min"}]}""")
        val minimal = defaults.declarativeTools.single()
        assertEquals("", minimal.description)
        assertEquals("", minimal.template)
        assertEquals("", minimal.effect)
        assertTrue(minimal.parameters.isEmpty())
    }

    @Test
    fun disablingDeclarativePluginRemovesRegisteredTool() = runBlocking {
        val root = Files.createTempDirectory("declarative-plugin")
        try {
            declarativeWriteManifest(root.resolve("greeter"), declarativeManifestJson)
            val toolRegistry = DeclarativeTestToolRegistry()
            val skillRegistry = DeclarativeTestSkillRegistry()
            val manager = DefaultPluginManager(
                pluginsRoot = root,
                environment = PluginEnvironment(
                    toolRegistry = toolRegistry,
                    skillRegistry = skillRegistry,
                    services = mapOf(BuiltinServices.EVENT_BUS to EventBusService()),
                ),
                registryFactory = CompiledPluginRegistry.default(),
            )
            manager.loadAll()
            assertEquals(1, toolRegistry.list().size)
            manager.disable("greeter")
            assertTrue(toolRegistry.list().isEmpty())
            assertEquals(PluginState.DISABLED, manager.list().single().state)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun enablingDeclarativePluginRegistersDeclaredSkill() = runBlocking {
        val root = Files.createTempDirectory("declarative-plugin")
        try {
            declarativeWriteManifest(root.resolve("greeter"), declarativeSkillManifestJson)
            val toolRegistry = DeclarativeTestToolRegistry()
            val skillRegistry = DeclarativeTestSkillRegistry()
            val manager = DefaultPluginManager(
                pluginsRoot = root,
                environment = PluginEnvironment(
                    toolRegistry = toolRegistry,
                    skillRegistry = skillRegistry,
                    services = mapOf(BuiltinServices.EVENT_BUS to EventBusService()),
                ),
                registryFactory = CompiledPluginRegistry.default(),
            )
            manager.loadAll()
            assertEquals(PluginState.ENABLED, manager.list().single().state)
            val skill = assertNotNull(skillRegistry.list().singleOrNull())
            assertEquals("greeter-guide", skill.id)
            assertEquals("use greet.hello with who", skill.prompt)
            assertEquals(setOf("greet", "greeting"), skill.triggers)
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
