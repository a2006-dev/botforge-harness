package com.botforge.harness.plugins

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.Skill
import com.botforge.harness.core.SkillRegistry
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolSpec
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking

class PluginRuntimeTest {

    private fun runtimeWriteManifest(dir: Path, text: String) {
        Files.createDirectories(dir)
        Files.writeString(dir.resolve(PluginDirectoryScanner.manifestFileName), text)
    }

    private fun runtimeSession(): SessionKey = SessionKey(
        platform = "test",
        botAccountId = "bot",
        chatType = ChatType.PRIVATE,
        chatId = "chat-1",
    )

    private class RuntimeToolRegistry : ToolRegistry {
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

    private class RuntimeSkillRegistry : SkillRegistry {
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

    @Test
    fun compiledEchoPluginEnablesAndRegistersToolAndSkill() = runBlocking {
        val root = Files.createTempDirectory("plugin-runtime")
        try {
            runtimeWriteManifest(
                root.resolve("echo"),
                """{"id":"echo","name":"Echo","version":"1.0.0","enabled":true}""",
            )
            val toolRegistry = RuntimeToolRegistry()
            val skillRegistry = RuntimeSkillRegistry()
            val bus = EventBusService()
            val catalog = ToolRegistryCatalog(toolRegistry, skillRegistry, setOf(BuiltinServices.EVENT_BUS))
            val manager = DefaultPluginManager(
                pluginsRoot = root,
                environment = PluginEnvironment(
                    toolRegistry = toolRegistry,
                    skillRegistry = skillRegistry,
                    catalog = catalog,
                    services = mapOf(BuiltinServices.EVENT_BUS to bus),
                ),
                registryFactory = CompiledPluginRegistry.default(),
            )
            manager.loadAll()
            val info = manager.list().single()
            assertEquals(PluginState.ENABLED, info.state)
            assertNull(info.lastError)
            val executor = assertNotNull(toolRegistry.get(EchoPlugin.TOOL_NAME))
            assertEquals("回显输入文本", executor.spec.description)
            assertEquals(listOf(EchoPlugin.TOOL_NAME), toolRegistry.list().map { it.name })
            assertTrue(skillRegistry.list().any { it.id == EchoPlugin.SKILL_ID })
            assertNotNull(manager.context("echo"))
            assertTrue(catalog.hasTool(EchoPlugin.TOOL_NAME))
            assertTrue(catalog.hasSkill(EchoPlugin.SKILL_ID))
            assertTrue(catalog.hasService(BuiltinServices.EVENT_BUS))
            assertEquals(false, catalog.hasSkill("absent-skill"))
            assertEquals(false, catalog.hasService("Absent"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun dispatchEventReachesHandlerRegisteredThroughContext() = runBlocking {
        val root = Files.createTempDirectory("plugin-runtime")
        try {
            runtimeWriteManifest(root.resolve("echo"), """{"id":"echo","enabled":true}""")
            val toolRegistry = RuntimeToolRegistry()
            val skillRegistry = RuntimeSkillRegistry()
            val bus = EventBusService()
            val manager = DefaultPluginManager(
                pluginsRoot = root,
                environment = PluginEnvironment(
                    toolRegistry = toolRegistry,
                    skillRegistry = skillRegistry,
                    services = mapOf(BuiltinServices.EVENT_BUS to bus),
                ),
                registryFactory = CompiledPluginRegistry.default(),
            )
            manager.loadAll()
            val received = mutableListOf<AgentEvent>()
            val ctx = assertNotNull(manager.context("echo"))
            ctx.onEvent { event -> received.add(event) }
            val event = AgentEvent.RunStarted("run-1", runtimeSession())
            manager.dispatchEvent(event)
            assertEquals(1, received.size)
            assertEquals(event, received.single())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun loadAllTwiceDisposesPreviousInstanceAndKeepsSingleRegistration() = runBlocking {
        val root = Files.createTempDirectory("plugin-runtime")
        try {
            runtimeWriteManifest(
                root.resolve("echo"),
                """{"id":"echo","name":"Echo","version":"1.0.0","enabled":true}""",
            )
            val toolRegistry = RuntimeToolRegistry()
            val skillRegistry = RuntimeSkillRegistry()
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
            val firstContext = assertNotNull(manager.context("echo"))
            manager.loadAll()
            val secondContext = assertNotNull(manager.context("echo"))
            assertTrue(firstContext !== secondContext)
            assertEquals(listOf(EchoPlugin.TOOL_NAME), toolRegistry.list().map { it.name })
            assertEquals(1, skillRegistry.list().count { it.id == EchoPlugin.SKILL_ID })
            assertEquals(PluginState.ENABLED, manager.list().single().state)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun attachEventForwarderDeliversRuntimeEventsToPluginHandler() = runBlocking {
        val root = Files.createTempDirectory("plugin-runtime")
        try {
            runtimeWriteManifest(root.resolve("echo"), """{"id":"echo","enabled":true}""")
            val toolRegistry = RuntimeToolRegistry()
            val skillRegistry = RuntimeSkillRegistry()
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
            val received = mutableListOf<AgentEvent>()
            assertNotNull(manager.context("echo")).onEvent { event -> received.add(event) }
            val started = AgentEvent.RunStarted("run-forward", runtimeSession())
            val finished = AgentEvent.RunFinished("run-forward", RunResult.Completed("done"))
            val job = manager.attachEventForwarder(flowOf(started, finished), this)
            job.join()
            assertEquals(listOf<AgentEvent>(started, finished), received)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun pluginStorageRoundTripsAndRejectsUnsafeIds() {
        val root = Files.createTempDirectory("plugin-storage")
        try {
            val storage = PluginStorage(root)
            storage.write("echo", "notes.txt", "hello")
            assertEquals("hello", storage.read("echo", "notes.txt"))
            assertEquals(root.resolve("echo"), storage.directoryFor("echo"))
            assertNull(storage.read("echo", "absent.txt"))
            assertFailsWith<IllegalArgumentException> { storage.directoryFor("../escape") }
            assertFailsWith<IllegalArgumentException> { storage.read("echo", "../notes.txt") }
            assertFailsWith<IllegalArgumentException> { storage.write("echo", "a/b", "x") }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun eventBusDeliversToEverySubscriberAndIsolatesFailures() {
        val bus = EventBusService()
        val first = mutableListOf<AgentEvent>()
        val second = mutableListOf<AgentEvent>()
        bus.subscribe { throw IllegalStateException("boom") }
        bus.subscribe { event -> first.add(event) }
        bus.subscribe { event -> second.add(event) }
        val event = AgentEvent.MessageProduced("run-1", "hi")
        bus.emit(event)
        assertEquals(listOf<AgentEvent>(event), first)
        assertEquals(listOf<AgentEvent>(event), second)
        assertEquals(3, bus.subscriberCount())
    }
}
