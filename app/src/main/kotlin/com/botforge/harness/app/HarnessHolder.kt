package com.botforge.harness.app

import android.content.Context
import com.botforge.harness.android.shell.RootShellExecutor
import com.botforge.harness.android.shell.ShizukuShellExecutor
import com.botforge.harness.android.store.ApprovalStoreSqlite
import com.botforge.harness.android.store.MemoryStoreSqlite
import com.botforge.harness.android.store.PersistentMemoryAdapter
import com.botforge.harness.android.store.RunStoreSqlite
import com.botforge.harness.android.store.ToolLedgerSqlite
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.ShellExecutorFactory
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.runtime.AssembledHarness
import com.botforge.harness.runtime.DefaultAgentRuntime
import com.botforge.harness.runtime.DefaultScheduler
import com.botforge.harness.runtime.HarnessAssembly
import com.botforge.harness.runtime.HarnessConfig
import com.botforge.harness.tools.shell.AppShellExecutor
import com.botforge.harness.tools.shell.ShellExecutorFactoryImpl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class HarnessHolder(context: Context) {

    private val appContext: Context = context.applicationContext

    private val recoveryScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val recoveryStarted: AtomicBoolean = AtomicBoolean(false)

    val runStore: RunStoreSqlite = RunStoreSqlite(appContext)

    val approvalStore: ApprovalStoreSqlite = ApprovalStoreSqlite(appContext)

    val toolLedger: ToolLedgerSqlite = ToolLedgerSqlite(appContext)

    private val memoryStore: MemoryStoreSqlite = MemoryStoreSqlite(appContext)

    private val memoryAdapter: PersistentMemoryAdapter = PersistentMemoryAdapter(memoryStore)

    val settings: HarnessSettings = HarnessSettings(appContext)

    private val toolTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_TOOL_TIMEOUT_MS

    private val shellExecutorFactory: ShellExecutorFactory = ShellExecutorFactoryImpl(
        normal = AppShellExecutor(toolTimeoutMs),
        shizuku = ShizukuShellExecutor(toolTimeoutMs),
        root = RootShellExecutor(toolTimeoutMs),
    )

    private val assembledDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val resolved = settings.toResolvedConfig(settings.loadModel())
        val pluginsDir = appContext.filesDir.toPath().resolve(PLUGINS_DIR_NAME)
        if (resolved == null) {
            HarnessAssembly.build(
                HarnessConfig(
                    baseDir = appContext.filesDir.toPath(),
                    taskStore = runStore,
                    modelGateway = OfflineModelGateway(),
                    modelId = DefaultAgentRuntime.DEFAULT_MODEL_ID,
                    pluginsDir = pluginsDir,
                    shellExecutorFactory = shellExecutorFactory,
                    approvalStore = approvalStore,
                    toolLedger = toolLedger,
                    memoryAdapter = memoryAdapter,
                )
            )
        } else {
            HarnessAssembly.build(
                HarnessConfig(
                    baseDir = appContext.filesDir.toPath(),
                    taskStore = runStore,
                    modelId = resolved.modelName,
                    pluginsDir = pluginsDir,
                    resolvedModelConfig = resolved,
                    shellExecutorFactory = shellExecutorFactory,
                    approvalStore = approvalStore,
                    toolLedger = toolLedger,
                    memoryAdapter = memoryAdapter,
                )
            )
        }
    }

    val assembled: AssembledHarness
        get() = assembledDelegate.value

    val runtime: DefaultAgentRuntime
        get() = assembledDelegate.value.runtime

    val scheduler: DefaultScheduler
        get() = assembledDelegate.value.scheduler

    val toolRegistry: ToolRegistry
        get() = assembledDelegate.value.toolRegistry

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
        recoveryScope.cancel()
        if (assembledDelegate.isInitialized()) {
            assembledDelegate.value.close()
        }
        runCatching { runStore.close() }
        runCatching { approvalStore.close() }
        runCatching { toolLedger.close() }
        runCatching { memoryStore.close() }
    }

    private companion object {
        const val PLUGINS_DIR_NAME = "plugins"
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
