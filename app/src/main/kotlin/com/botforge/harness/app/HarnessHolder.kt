package com.botforge.harness.app

import android.content.Context
import com.botforge.harness.android.shell.RootShellExecutor
import com.botforge.harness.android.shell.ShizukuShellExecutor
import com.botforge.harness.android.store.ApprovalStoreSqlite
import com.botforge.harness.android.store.RunStoreSqlite
import com.botforge.harness.android.store.ToolLedgerSqlite
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutorFactory
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.memory.MemoryEngineAdapter
import com.botforge.harness.memory.engine.MemoryEngineFactory
import com.botforge.harness.model.DefaultModelGateway
import com.botforge.harness.model.DefaultModelProviderFactory
import com.botforge.harness.runtime.AssembledHarness
import com.botforge.harness.runtime.DefaultAgentRuntime
import com.botforge.harness.runtime.DefaultScheduler
import com.botforge.harness.runtime.EventStreamServer
import com.botforge.harness.runtime.EventStreamService
import com.botforge.harness.runtime.HarnessAssembly
import com.botforge.harness.runtime.HarnessConfig
import com.botforge.harness.tools.shell.AppShellExecutor
import com.botforge.harness.tools.shell.ShellExecutorFactoryImpl
import com.botforge.memory.LocalHashEmbeddingProvider
import com.botforge.memory.storage.android.AndroidMemoryDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

class HarnessHolder(context: Context) {

    private val appContext: Context = context.applicationContext

    private val recoveryScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val recoveryStarted: AtomicBoolean = AtomicBoolean(false)

    val runStore: RunStoreSqlite = RunStoreSqlite(appContext)

    val approvalStore: ApprovalStoreSqlite = ApprovalStoreSqlite(appContext)

    val toolLedger: ToolLedgerSqlite = ToolLedgerSqlite(appContext)

    private val memoryDaoDelegate: Lazy<AndroidMemoryDao> = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AndroidMemoryDao(appContext, MEMORY_DB_NAME)
    }

    private val eventStreamScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val eventStreamServerDelegate: Lazy<EventStreamServer> =
        lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            EventStreamServer(
                service = EventStreamService(runtime),
                bindAddress = EVENT_STREAM_BIND_ADDRESS,
                port = EVENT_STREAM_PORT,
            )
        }

    val settings: HarnessSettings = HarnessSettings(appContext)

    private val configuredModelDelegate: Lazy<String?> = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        settings.toResolvedConfig(settings.loadModel())?.modelName
    }

    private val configuredModel = MutableStateFlow<String?>(null)

    val configuredModelName: StateFlow<String?> = configuredModel.asStateFlow()

    fun refreshConfiguredModel() {
        configuredModel.value = runCatching {
            settings.toResolvedConfig(settings.loadModel())?.modelName
        }.getOrNull()
    }

    @Volatile
    private var memoryAdapterRef: MemoryEngineAdapter? = null

    private val toolTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_TOOL_TIMEOUT_MS

    private val shellExecutorFactory: ShellExecutorFactory = ShellExecutorFactoryImpl(
        normal = AppShellExecutor(toolTimeoutMs),
        shizuku = ShizukuShellExecutor(toolTimeoutMs),
        root = RootShellExecutor(toolTimeoutMs),
    )

    private val assembledDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val modelSettings = settings.loadModel()
        val resolved = settings.toResolvedConfig(modelSettings)
        val pluginsDir = appContext.filesDir.toPath().resolve(PLUGINS_DIR_NAME)
        val modelId = resolved?.modelName ?: DefaultAgentRuntime.DEFAULT_MODEL_ID
        val gateway: ModelGateway? = resolved?.let {
            DefaultModelGateway(listOf(DefaultModelProviderFactory.create(it)))
        }
        val port = MemoryEngineFactory.createPort(
            dao = memoryDaoDelegate.value,
            modelId = modelId,
            modelContextWindow = DefaultAgentRuntime.DEFAULT_MODEL_WINDOW,
            gateway = gateway,
            embeddingProvider = LocalHashEmbeddingProvider(),
        )
        val adapter = MemoryEngineAdapter(port, modelId)
        memoryAdapterRef = adapter
        val config = if (resolved == null) {
            HarnessConfig(
                baseDir = appContext.filesDir.toPath(),
                taskStore = runStore,
                modelGateway = OfflineModelGateway(),
                modelId = DefaultAgentRuntime.DEFAULT_MODEL_ID,
                pluginsDir = pluginsDir,
                shellExecutorFactory = shellExecutorFactory,
                approvalStore = approvalStore,
                toolLedger = toolLedger,
                memoryAdapter = adapter,
                maxInputTokensPerRun = modelSettings.maxInputTokensPerRun,
                maxOutputTokensPerRun = modelSettings.maxOutputTokensPerRun,
                maxCostUsdPerRun = modelSettings.maxCostUsdPerRun,
            )
        } else {
            HarnessConfig(
                baseDir = appContext.filesDir.toPath(),
                taskStore = runStore,
                modelGateway = gateway,
                modelId = resolved.modelName,
                pluginsDir = pluginsDir,
                shellExecutorFactory = shellExecutorFactory,
                approvalStore = approvalStore,
                toolLedger = toolLedger,
                memoryAdapter = adapter,
                maxInputTokensPerRun = modelSettings.maxInputTokensPerRun,
                maxOutputTokensPerRun = modelSettings.maxOutputTokensPerRun,
                maxCostUsdPerRun = modelSettings.maxCostUsdPerRun,
            )
        }
        HarnessAssembly.build(config)
    }

    val assembled: AssembledHarness
        get() = assembledDelegate.value

    val runtime: DefaultAgentRuntime
        get() = assembledDelegate.value.runtime

    val scheduler: DefaultScheduler
        get() = assembledDelegate.value.scheduler

    val toolRegistry: ToolRegistry
        get() = assembledDelegate.value.toolRegistry

    val memoryAdapter: MemoryEngineAdapter?
        get() {
            if (!assembledDelegate.isInitialized()) return null
            assembledDelegate.value
            return memoryAdapterRef
        }

    val memoryDao: AndroidMemoryDao?
        get() = runCatching {
            assembledDelegate.value
            memoryDaoDelegate.value
        }.getOrNull()

    private val eventStreamServer: EventStreamServer?
        get() {
            if (!assembledDelegate.isInitialized()) return null
            return eventStreamServerDelegate.value
        }

    val eventStreamPort: Int
        get() = eventStreamServer?.boundPort ?: 0

    fun eventStreamEndpoint(sessionId: String, afterSeq: Long): String? {
        val server = eventStreamServer ?: return null
        if (server.boundPort <= 0) return null
        return server.endpointFor(sessionId, afterSeq)
    }

    fun eventStreamEndpointForRun(sessionId: String, afterSeq: Long, runId: String): String? {
        val base = eventStreamEndpoint(sessionId, afterSeq) ?: return null
        if (runId.isBlank()) return base
        val encoded = runCatching { URLEncoder.encode(runId, "UTF-8") }.getOrElse { runId }
        return "$base&run_id=$encoded"
    }

    fun startEventStream() {
        val server = eventStreamServer ?: return
        if (server.boundPort > 0) return
        eventStreamScope.launch {
            try {
                server.start()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return@launch
            }
        }
    }

    val availableShellTiers: Set<PrivilegeTier>
        get() = assembledDelegate.value.shellGateway.availableTiers()

    fun recover() {
        if (!recoveryStarted.compareAndSet(false, true)) return
        recoveryScope.launch {
            try {
                scheduler.recover()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return@launch
            }
        }
    }

    fun resumeRun(runId: String): Boolean {
        if (runId.isBlank()) return false
        if (!assembledDelegate.isInitialized()) return false
        assembledDelegate.value.scheduler.schedule(runId)
        return true
    }

    fun close() {
        eventStreamScope.cancel()
        if (eventStreamServerDelegate.isInitialized()) {
            val server = eventStreamServerDelegate.value
            if (server.boundPort > 0) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    runCatching { server.stop() }
                }
            }
        }
        recoveryScope.cancel()
        if (assembledDelegate.isInitialized()) {
            assembledDelegate.value.close()
        }
        if (memoryDaoDelegate.isInitialized()) runCatching { memoryDaoDelegate.value.close() }
        runCatching { runStore.close() }
        runCatching { approvalStore.close() }
        runCatching { toolLedger.close() }
    }

    private companion object {
        const val PLUGINS_DIR_NAME = "plugins"
        const val MEMORY_DB_NAME = "memengine.db"
        const val EVENT_STREAM_BIND_ADDRESS = "127.0.0.1"
        const val EVENT_STREAM_PORT = 0
    }
}

private class OfflineModelGateway : ModelGateway {

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(OFFLINE_NOTICE))
        emit(ModelStreamEvent.Done)
    }

    private companion object {
        const val OFFLINE_NOTICE = "未配置模型提供方，Harness 以离线模式运行。"
    }
}
