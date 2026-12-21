package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.AgentEventSink
import com.botforge.harness.core.ApprovalPolicy
import com.botforge.harness.core.ApprovalStore
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.EventJournal
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelProvider
import com.botforge.harness.core.PromptSection
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ShellExecutorFactory
import com.botforge.harness.core.SkillRegistry
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.ToolExecutionLedger
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.mcp.DefaultMcpManager
import com.botforge.harness.mcp.McpManager
import com.botforge.harness.mcp.McpServerConfig
import com.botforge.harness.mcp.McpToolBridge
import com.botforge.harness.memory.MemoryEngineAdapter
import com.botforge.harness.memory.MemoryEnginePort
import com.botforge.harness.model.ClaudeProvider
import com.botforge.harness.model.DefaultModelGateway
import com.botforge.harness.model.DefaultModelProviderFactory
import com.botforge.harness.model.OpenAiCompatibleProvider
import com.botforge.harness.model.ResolvedModelConfig
import com.botforge.harness.plugins.BuiltinServices
import com.botforge.harness.plugins.CompiledPluginRegistry
import com.botforge.harness.plugins.DefaultPluginManager
import com.botforge.harness.plugins.EventBusService
import com.botforge.harness.plugins.PluginEnvironment
import com.botforge.harness.plugins.PluginManager
import com.botforge.harness.plugins.PluginStorage
import com.botforge.harness.plugins.ToolRegistryCatalog
import com.botforge.harness.skills.BuiltinSkills
import com.botforge.harness.skills.SkillDirectoryLoader
import com.botforge.harness.tools.BuiltinTools
import com.botforge.harness.tools.DefaultApprovalService
import com.botforge.harness.tools.DefaultPolicyEngine
import com.botforge.harness.tools.DefaultSubagentManager
import com.botforge.harness.tools.DefaultToolRegistry
import com.botforge.harness.tools.SubagentDelivery
import com.botforge.harness.tools.shell.ShellExecutors
import com.botforge.harness.tools.shell.ShellGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

data class HarnessConfig(
    val baseDir: Path,
    val taskStore: TaskStore,
    val modelGateway: ModelGateway? = null,
    val providers: List<ModelProvider> = emptyList(),
    val apiKey: String = "",
    val baseUrl: String = "",
    val modelId: String = DefaultAgentRuntime.DEFAULT_MODEL_ID,
    val systemPromptExtras: String = "",
    val maxTurns: Int = DefaultAgentRuntime.DEFAULT_MAX_TURNS,
    val toolTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_TOOL_TIMEOUT_MS,
    val approvalTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_APPROVAL_TIMEOUT_MS,
    val subagentLimit: Int = DefaultSubagentManager.DEFAULT_LIMIT,
    val pluginsDir: Path? = null,
    val memoryEngine: MemoryEnginePort? = null,
    val mcpServers: List<McpServerConfig> = emptyList(),
    val resolvedModelConfig: ResolvedModelConfig? = null,
    val approvalPolicy: (SessionKey) -> ApprovalPolicy = { ApprovalPolicy.ASK },
    val shellTier: () -> PrivilegeTier = { PrivilegeTier.NORMAL },
    val shellExecutorFactory: ShellExecutorFactory? = null,
    val approvalStore: ApprovalStore? = null,
    val toolLedger: ToolExecutionLedger? = null,
    val memoryAdapter: MemoryAdapter? = null,
    val attachmentStore: AttachmentStore? = null,
    val modelTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_MODEL_TIMEOUT_MS,
    val modelContextWindow: Int = DefaultAgentRuntime.DEFAULT_MODEL_WINDOW,
    val maxInputTokensPerRun: Int = 0,
    val maxOutputTokensPerRun: Int = 0,
    val maxCostUsdPerRun: Double = 0.0,
)

class AssembledHarness(
    val runtime: DefaultAgentRuntime,
    val scheduler: DefaultScheduler,
    val toolRegistry: ToolRegistry,
    val pluginManager: PluginManager?,
    val mcpManager: McpManager?,
    val mcpBridge: McpToolBridge,
    val skillRegistry: SkillRegistry,
    val subagentManager: DefaultSubagentManager,
    val approvalService: DefaultApprovalService,
    val shellGateway: ShellGateway,
    private val memoryAdapter: MemoryAdapter,
    private val scope: CoroutineScope,
    private val forwarderJobs: MutableList<Job>,
) {

    private val closed = AtomicBoolean(false)

    suspend fun connectMcp(config: McpServerConfig): List<String> {
        val manager = requireNotNull(mcpManager) { "MCP manager is not available" }
        return mcpBridge.registerServer(manager.connect(config))
    }

    suspend fun disconnectMcp(serverId: String) {
        mcpBridge.unregisterServer(serverId)
        mcpManager?.disconnect(serverId)
    }

    fun publishEvent(event: AgentEvent) {
        (pluginManager as? DefaultPluginManager)?.dispatchEvent(event)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        forwarderJobs.forEach { job -> runCatching { job.cancel() } }
        forwarderJobs.clear()
        runCatching { runBlocking { closeSuspend() } }
        runCatching { scope.cancel() }
    }

    private suspend fun closeSuspend() {
        mcpManager?.let { mcp ->
            mcp.connections().forEach { connection ->
                runCatching { mcpBridge.unregisterServer(connection.id) }
                runCatching { mcp.disconnect(connection.id) }
            }
        }
        pluginManager?.let { plugins ->
            plugins.list().forEach { info ->
                runCatching { plugins.disable(info.id) }
            }
        }
        runCatching { memoryAdapter.close() }
    }
}

object HarnessAssembly {

    const val EXTRA_SECTION_ORDER: Int = 400
    const val SPILL_DIR_NAME: String = "spill"
    const val SKILLS_DIR_NAME: String = "skills"
    const val PLUGIN_DATA_DIR_NAME: String = "plugin-data"
    const val ATTACHMENTS_DIR_NAME: String = "attachments"
    const val TRACE_DIR_NAME: String = "traces"
    const val CLAUDE_MODEL_PREFIX: String = "claude"

    fun build(config: HarnessConfig): AssembledHarness {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val modelGateway = buildGateway(config)
        val memoryAdapter = buildMemoryAdapter(config)
        val contextManager = DefaultContextManager(memoryAdapter)
        val systemPromptBuilder = buildSystemPromptBuilder(config)
        val toolRegistry = DefaultToolRegistry()
        val skillRegistry = BuiltinSkills.registry(SkillDirectoryLoader(config.baseDir.resolve(SKILLS_DIR_NAME)))
        val policyEngine = DefaultPolicyEngine(config.approvalPolicy)
        val approvalService = DefaultApprovalService(
            defaultTimeoutMs = config.approvalTimeoutMs,
            store = config.approvalStore,
        )
        val tokenMeter = DefaultTokenMeter()
        val resultPruner = DefaultToolResultPruner()
        val spillStore = FilesSpillStore(config.baseDir.resolve(SPILL_DIR_NAME).toFile())
        val attachmentStore = config.attachmentStore
            ?: FilesAttachmentStore(config.baseDir.resolve(ATTACHMENTS_DIR_NAME).toFile())
        val sessionQueue = DefaultSessionQueue()
        val sessionManager = DefaultSessionManager()
        var pluginManagerRef: DefaultPluginManager? = null
        val forwarderJobs = CopyOnWriteArrayList<Job>()
        val eventSink = AgentEventSink { _, events ->
            val manager = pluginManagerRef
            if (manager != null) {
                val job = manager.attachEventForwarder(events, scope)
                forwarderJobs.add(job)
                job.invokeOnCompletion { forwarderJobs.remove(job) }
            }
        }

        val shellFactory = config.shellExecutorFactory ?: ShellExecutors.jvmDefault(config.toolTimeoutMs)
        val shellGateway = ShellGateway(shellFactory, config.shellTier)
        val eventJournal = EventJournal()
        val traceSink = JsonlTraceStore(config.baseDir.resolve(TRACE_DIR_NAME).resolve("runs.jsonl"))

        val createRuntime: () -> DefaultAgentRuntime = {
            HarnessRuntime.create(
                modelGateway = modelGateway,
                toolRegistry = toolRegistry,
                policyEngine = policyEngine,
                approvalService = approvalService,
                memoryAdapter = memoryAdapter,
                spillStore = spillStore,
                contextManager = contextManager,
                tokenMeter = tokenMeter,
                resultPruner = resultPruner,
                sessionQueue = sessionQueue,
                sessionManager = sessionManager,
                systemPromptBuilder = systemPromptBuilder,
                skillRegistry = skillRegistry,
                taskStore = config.taskStore,
                attachmentStore = attachmentStore,
                modelId = config.modelId,
                maxTurnsDefault = config.maxTurns,
                toolTimeoutMs = config.toolTimeoutMs,
                approvalTimeoutMs = config.approvalTimeoutMs,
                scope = scope,
                eventSink = eventSink,
                toolLedger = config.toolLedger,
                modelTimeoutMs = config.modelTimeoutMs,
                modelContextWindow = config.modelContextWindow,
                toolFilter = { tools -> shellGateway.filterTools(tools) },
                eventJournal = eventJournal,
                traceSink = traceSink,
                maxInputTokensPerRun = config.maxInputTokensPerRun,
                maxOutputTokensPerRun = config.maxOutputTokensPerRun,
                maxCostUsdPerRun = config.maxCostUsdPerRun,
            )
        }

        val subagentManager = DefaultSubagentManager(
            runtimeFactory = { _, _, _ -> createRuntime() },
            limit = config.subagentLimit,
            scope = scope,
        )

        val runtime = createRuntime()
        val delivery = SubagentDelivery(subagentManager, sessionQueue, runtime)
        BuiltinTools.registryWith(toolRegistry, config.baseDir.toFile(), subagentManager, delivery)
        if (shellGateway.availableTiers().contains(config.shellTier())) {
            val shellTool = BuiltinTools.shell(shellGateway, config.shellTier())
            toolRegistry.register(shellTool.spec, shellTool)
        }

        val mcpManager = DefaultMcpManager()
        val mcpBridge = McpToolBridge(toolRegistry)

        scope.launch {
            config.mcpServers.forEach { server ->
                runCatching { mcpBridge.registerServer(mcpManager.connect(server)) }
            }
        }

        val scheduler = HarnessRuntime.scheduler(
            taskStore = config.taskStore,
            runtimeProvider = { runtime },
            approvalTimeoutMs = config.approvalTimeoutMs,
            toolLedger = config.toolLedger,
            approvalStore = config.approvalStore,
        )
        val eventBusService = EventBusService()
        val pluginStorage = PluginStorage(config.baseDir.resolve(PLUGIN_DATA_DIR_NAME))
        val pluginServices: Map<String, Any> = mapOf(
            BuiltinServices.MODEL_GATEWAY to modelGateway,
            BuiltinServices.POLICY_ENGINE to policyEngine,
            BuiltinServices.EVENT_BUS to eventBusService,
            BuiltinServices.CONTEXT_MANAGER to contextManager,
            BuiltinServices.STORAGE to pluginStorage,
            BuiltinServices.TOOL_REGISTRY to toolRegistry,
            BuiltinServices.SKILL_REGISTRY to skillRegistry,
        )
        val pluginManager = config.pluginsDir?.let { pluginsRoot ->
            DefaultPluginManager(
                pluginsRoot = pluginsRoot,
                environment = PluginEnvironment(
                    toolRegistry = toolRegistry,
                    skillRegistry = skillRegistry,
                    catalog = ToolRegistryCatalog(toolRegistry, skillRegistry, pluginServices.keys),
                    services = pluginServices,
                ),
                registryFactory = CompiledPluginRegistry.default(),
            )
        }
        pluginManagerRef = pluginManager

        val assembled = AssembledHarness(
            runtime = runtime,
            scheduler = scheduler,
            toolRegistry = toolRegistry,
            pluginManager = pluginManager,
            mcpManager = mcpManager,
            mcpBridge = mcpBridge,
            skillRegistry = skillRegistry,
            subagentManager = subagentManager,
            approvalService = approvalService,
            shellGateway = shellGateway,
            memoryAdapter = memoryAdapter,
            scope = scope,
            forwarderJobs = forwarderJobs,
        )

        pluginManager?.let { plugins ->
            scope.launch { runCatching { plugins.loadAll() } }
        }

        scope.launch {
            runCatching { config.toolLedger?.markStaleAsUnknown() }
            runCatching { approvalService.expirePending() }
        }

        return assembled
    }

    private fun buildGateway(config: HarnessConfig): ModelGateway {
        val supplied = config.modelGateway
        if (supplied != null) return supplied
        if (config.providers.isNotEmpty()) return DefaultModelGateway(config.providers)
        val resolved = config.resolvedModelConfig
        if (resolved != null) return DefaultModelGateway(listOf(DefaultModelProviderFactory.create(resolved)))
        require(config.baseUrl.isNotBlank()) {
            "HarnessConfig 需要 modelGateway、providers 或 baseUrl 之一"
        }
        val provider: ModelProvider =
            if (config.modelId.startsWith(CLAUDE_MODEL_PREFIX, ignoreCase = true)) {
                ClaudeProvider(baseUrl = config.baseUrl, apiKey = config.apiKey)
            } else {
                OpenAiCompatibleProvider(baseUrl = config.baseUrl, apiKey = config.apiKey)
            }
        return DefaultModelGateway(listOf(provider))
    }

    private fun buildMemoryAdapter(config: HarnessConfig): MemoryAdapter {
        config.memoryAdapter?.let { return it }
        val engine = config.memoryEngine ?: return InMemoryMemoryAdapter()
        return MemoryEngineAdapter(engine, config.modelId)
    }

    private fun buildSystemPromptBuilder(config: HarnessConfig): DefaultSystemPromptBuilder {
        val builder = DefaultSystemPromptBuilder()
        if (config.systemPromptExtras.isNotBlank()) {
            builder.add(
                PromptSection(
                    name = DefaultSystemPromptBuilder.NAME_EXTRA,
                    order = EXTRA_SECTION_ORDER,
                    text = { config.systemPromptExtras },
                    interpolate = false,
                )
            )
        }
        return builder
    }
}
