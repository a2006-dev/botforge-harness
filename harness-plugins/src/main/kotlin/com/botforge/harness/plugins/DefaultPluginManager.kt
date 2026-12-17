package com.botforge.harness.plugins

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.Skill
import com.botforge.harness.core.SkillRegistry
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolSpec
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

object BuiltinServices {
    const val TOOL_REGISTRY: String = "ToolRegistry"
    const val SKILL_REGISTRY: String = "SkillRegistry"
    const val EVENT_BUS: String = "EventBus"
    const val MODEL_GATEWAY: String = "ModelGateway"
    const val CONTEXT_MANAGER: String = "ContextManager"
    const val POLICY_ENGINE: String = "PolicyEngine"
    const val STORAGE: String = "Storage"
}

class PluginEnvironment(
    val toolRegistry: ToolRegistry? = null,
    val skillRegistry: SkillRegistry? = null,
    val catalog: PluginCatalog? = null,
    val services: Map<String, Any> = emptyMap(),
    val logger: PluginLogger = NoopPluginLogger,
)

class DefaultPluginManager(
    private val pluginsRoot: Path? = null,
    private val environment: PluginEnvironment = PluginEnvironment(),
    private val registryFactory: (PluginManifest, Path?) -> Plugin? = { _, _ -> null },
) : PluginManager {

    private val mutex = Mutex()
    private val records = LinkedHashMap<String, PluginRecord>()
    private val toolOwners = LinkedHashMap<String, String>()
    private val issues = CopyOnWriteArrayList<PluginScanIssue>()
    private val handlers = CopyOnWriteArrayList<EventHandlerRegistration>()
    private val contexts = ConcurrentHashMap<String, ManagedPluginContext>()

    private val sink = object : PluginRegistrationSink {
        override fun registerTool(pluginId: String, spec: ToolSpec, executor: ToolExecutor): Boolean {
            val registry = environment.toolRegistry
            if (registry == null) {
                log("plugin $pluginId could not register tool ${spec.name}: ToolRegistry unavailable")
                return false
            }
            val owner = toolOwners[spec.name]
            if (registry.get(spec.name) != null && owner != pluginId) {
                log("plugin $pluginId could not register tool ${spec.name}: name already taken")
                return false
            }
            registry.register(spec, executor)
            toolOwners[spec.name] = pluginId
            return true
        }

        override fun registerSkill(pluginId: String, skill: Skill): Boolean {
            val registry = environment.skillRegistry
            if (registry == null) {
                log("plugin $pluginId could not register skill ${skill.id}: SkillRegistry unavailable")
                return false
            }
            registry.register(skill)
            return true
        }

        override fun addEventHandler(pluginId: String, handler: (AgentEvent) -> Unit): Subscription {
            val bus = eventBus()
            if (bus != null) return bus.subscribe(handler)
            val registration = EventHandlerRegistration(pluginId, handler)
            handlers += registration
            return Subscription { handlers.remove(registration) }
        }

        override fun removeEventHandler(subscription: Subscription) {
            subscription.cancel()
        }

        override fun unregisterTool(name: String, executor: ToolExecutor) {
            val registry = environment.toolRegistry ?: return
            if (registry.get(name) !== executor) return
            registry.unregister(name)
            toolOwners.remove(name)
        }

        override fun unregisterSkill(id: String) {
            environment.skillRegistry?.unregister(id)
        }
    }

    override suspend fun loadAll() {
        mutex.withLock {
            val root = pluginsRoot
            if (root == null) {
                log("loadAll skipped: plugins root is not configured")
                return
            }
            val results = PluginDirectoryScanner.scanWithIssues(root)
            val scannedIds = LinkedHashSet<String>()
            results.forEach { result ->
                when (result) {
                    is PluginScanResult.Skipped -> {
                        issues += result.issue
                        log("plugin skipped in ${result.directory}: ${result.reason}")
                    }
                    is PluginScanResult.Loaded -> {
                        val candidate = result.candidate
                        val manifest = candidate.manifest
                        if (!scannedIds.add(manifest.id)) {
                            val issue = PluginScanIssue(
                                directory = candidate.directory.toString(),
                                manifestPath = candidate.manifestPath.toString(),
                                reason = "duplicate plugin id ${manifest.id}",
                            )
                            issues += issue
                            log("plugin skipped in ${result.directory}: ${issue.reason}")
                        } else {
                            if (records.containsKey(manifest.id)) disableInternal(manifest.id)
                            records[manifest.id] = newRecord(manifest, candidate.directory)
                        }
                    }
                }
            }
            val stale = records.keys.filter { it !in scannedIds }
            stale.forEach { id ->
                runCatching { disableInternal(id) }
                records.remove(id)
            }
            records.keys.toList().forEach { id ->
                val record = records[id] ?: return@forEach
                if (record.manifest.enabled) {
                    runCatching { enableInternal(id) }.onFailure { error ->
                        log("plugin $id could not be enabled", error)
                    }
                }
            }
        }
    }

    override suspend fun enable(pluginId: String): Boolean = mutex.withLock {
        enableInternal(pluginId)
    }

    override suspend fun disable(pluginId: String) {
        mutex.withLock { disableInternal(pluginId) }
    }

    override suspend fun reload(pluginId: String) {
        mutex.withLock { reloadInternal(pluginId) }
    }

    override fun list(): List<PluginInfo> = records.values.map { it.toInfo() }

    fun scanIssues(): List<PluginScanIssue> = issues.toList()

    fun context(pluginId: String): PluginContext? = contexts[pluginId]

    fun dispatchEvent(event: AgentEvent) {
        handlers.toList().forEach { registration ->
            runCatching { registration.handler(event) }.onFailure { error ->
                log("plugin ${registration.pluginId} failed handling event", error)
            }
        }
        eventBus()?.emit(event)
    }

    fun attachEventForwarder(events: Flow<AgentEvent>, scope: CoroutineScope): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            events.collect { event ->
                dispatchEvent(event)
                if (event is AgentEvent.RunFinished) cancel()
            }
        }

    fun eventBus(): EventBusService? =
        environment.services[BuiltinServices.EVENT_BUS] as? EventBusService

    private fun enableInternal(pluginId: String): Boolean {
        val record = records[pluginId] ?: run {
            log("enable failed: plugin $pluginId is not loaded")
            return false
        }
        if (record.state == PluginState.ENABLED) return true
        val manifest = record.manifest
        if (manifest.apiVersion > PluginManifest.supportedApiVersion) {
            return markUnavailable(
                record,
                "unsupported apiVersion ${manifest.apiVersion} (supported ${PluginManifest.supportedApiVersion})",
            )
        }
        val missingServices = manifest.requires.filter { !hasService(it) }
        val missingTools = manifest.tools.filter { !hasTool(it) }
        val missingSkills = manifest.skills.filter { !hasSkill(it) }
        if (missingServices.isNotEmpty() || missingTools.isNotEmpty() || missingSkills.isNotEmpty()) {
            record.missingServices = missingServices
            record.missingTools = missingTools
            record.missingSkills = missingSkills
            return markUnavailable(record, describeMissing(missingServices, missingTools, missingSkills))
        }
        val plugin = resolvePlugin(record)
        if (plugin == null) {
            return markUnavailable(record, "no compiled plugin implementation for id '$pluginId'")
        }
        val ctx = ManagedPluginContext(
            pluginId = pluginId,
            config = configOf(record.manifest, record.directory),
            sink = sink,
            serviceProvider = { type -> serviceByName(type) },
        )
        contexts[pluginId] = ctx
        val enabled = runCatching { plugin.onEnable(ctx) }
        if (enabled.isFailure) {
            val error = enabled.exceptionOrNull()
            log("plugin $pluginId onEnable threw", error)
            ctx.dispose()
            contexts.remove(pluginId)
            record.state = PluginState.FAILED
            record.available = false
            record.lastError = error?.message ?: error?.javaClass?.simpleName ?: "onEnable failed"
            return false
        }
        record.plugin = plugin
        record.context = ctx
        record.state = PluginState.ENABLED
        record.available = true
        record.missingServices = emptyList()
        record.missingTools = emptyList()
        record.missingSkills = emptyList()
        record.lastError = null
        return true
    }

    private fun markUnavailable(record: PluginRecord, reason: String): Boolean {
        record.state = PluginState.DISABLED
        record.available = false
        record.lastError = reason
        log("plugin ${record.manifest.id} pending: $reason")
        return false
    }

    private fun disableInternal(pluginId: String) {
        val record = records[pluginId] ?: run {
            log("disable failed: plugin $pluginId is not loaded")
            return
        }
        val plugin = record.plugin
        val ctx = record.context
        if (plugin != null && ctx != null) {
            runCatching { plugin.onDisable(ctx) }.onFailure { error ->
                log("plugin $pluginId onDisable threw", error)
            }
        }
        ctx?.dispose()
        contexts.remove(pluginId)
        record.plugin = null
        record.context = null
        record.state = PluginState.DISABLED
    }

    private fun reloadInternal(pluginId: String) {
        val record = records[pluginId] ?: run {
            log("reload failed: plugin $pluginId is not loaded")
            return
        }
        val wasEnabled = record.state == PluginState.ENABLED
        disableInternal(pluginId)
        val directory = record.directory
        if (directory != null) {
            val result = PluginDirectoryScanner.scanDirectory(directory)
            when (result) {
                is PluginScanResult.Skipped -> {
                    issues += result.issue
                    log("plugin $pluginId reload skipped: ${result.reason}")
                }
                is PluginScanResult.Loaded -> {
                    record.manifest = result.candidate.manifest
                    record.manifestPath = result.candidate.manifestPath
                }
            }
        }
        if (wasEnabled || record.manifest.enabled) {
            enableInternal(pluginId)
        }
    }

    private fun newRecord(manifest: PluginManifest, directory: Path?): PluginRecord =
        PluginRecord(
            manifest = manifest,
            directory = directory,
            state = if (manifest.enabled) PluginState.DISCOVERED else PluginState.DISABLED,
        )

    private fun resolvePlugin(record: PluginRecord): Plugin? {
        return runCatching { registryFactory(record.manifest, record.directory) }
            .onFailure { error -> log("plugin ${record.manifest.id} registry factory threw", error) }
            .getOrNull()
            ?.takeIf { it.id == record.manifest.id }
    }

    private fun configOf(manifest: PluginManifest, directory: Path?): JsonObject {
        val inline = manifest.config
        if (directory == null) return inline
        val configFile = directory.resolve(configFileName)
        if (!Files.isRegularFile(configFile)) return inline
        val external = runCatching {
            PluginManifest.json.parseToJsonElement(Files.readString(configFile)) as? JsonObject
        }.onFailure { error ->
            log("plugin ${manifest.id} config.json could not be read", error)
        }.getOrNull() ?: return inline
        return JsonObject(inline + external)
    }

    private fun hasTool(name: String): Boolean {
        if (environment.toolRegistry?.get(name) != null) return true
        return environment.catalog?.hasTool(name) == true
    }

    private fun hasSkill(id: String): Boolean {
        if (environment.skillRegistry?.list()?.any { it.id == id } == true) return true
        return environment.catalog?.hasSkill(id) == true
    }

    private fun hasService(name: String): Boolean {
        if (environment.services.containsKey(name)) return true
        if (environment.services.keys.any { it.equals(name, ignoreCase = true) }) return true
        if (name.equals(BuiltinServices.TOOL_REGISTRY, ignoreCase = true) && environment.toolRegistry != null) {
            return true
        }
        if (name.equals(BuiltinServices.SKILL_REGISTRY, ignoreCase = true) && environment.skillRegistry != null) {
            return true
        }
        return environment.catalog?.hasService(name) == true
    }

    private fun serviceByName(type: Class<*>): Any? {
        val name = type.simpleName
        if (type.isInstance(environment.toolRegistry)) return environment.toolRegistry
        if (type.isInstance(environment.skillRegistry)) return environment.skillRegistry
        environment.services[name]?.let { return it }
        return environment.services.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?: environment.services.values.firstOrNull { type.isInstance(it) }
    }

    private fun describeMissing(
        missingServices: List<String>,
        missingTools: List<String>,
        missingSkills: List<String>,
    ): String = buildList {
        if (missingServices.isNotEmpty()) add("missing services: ${missingServices.joinToString(", ")}")
        if (missingTools.isNotEmpty()) add("missing tools: ${missingTools.joinToString(", ")}")
        if (missingSkills.isNotEmpty()) add("missing skills: ${missingSkills.joinToString(", ")}")
    }.joinToString("; ")

    private fun log(message: String, error: Throwable? = null) {
        environment.logger.record(message, error)
    }

    private data class EventHandlerRegistration(
        val pluginId: String,
        val handler: (AgentEvent) -> Unit,
    )

    private class PluginRecord(
        var manifest: PluginManifest,
        val directory: Path?,
        var manifestPath: Path? = null,
        var state: PluginState = PluginState.DISCOVERED,
        var available: Boolean = true,
        var missingServices: List<String> = emptyList(),
        var missingTools: List<String> = emptyList(),
        var missingSkills: List<String> = emptyList(),
        var lastError: String? = null,
        var plugin: Plugin? = null,
        var context: ManagedPluginContext? = null,
    ) {
        fun toInfo(): PluginInfo = PluginInfo(
            id = manifest.id,
            manifest = manifest,
            directory = directory?.toString(),
            state = state,
            available = available,
            missingTools = missingTools,
            missingSkills = missingSkills,
            missingServices = missingServices,
            lastError = lastError,
        )
    }

    companion object {
        const val configFileName: String = "config.json"
    }
}

