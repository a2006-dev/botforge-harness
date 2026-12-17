package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.RunState
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.UserIdentity
import com.botforge.harness.plugins.DefaultPluginManager
import com.botforge.harness.plugins.PluginDirectoryScanner
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val PLUGIN_LIFECYCLE_ID: String = "declarative-lifecycle"
private const val PLUGIN_LIFECYCLE_TOOL: String = "declarative.lifecycle"
private const val PLUGIN_LIFECYCLE_REPLY: String = "插件生命周期回复"
private const val PLUGIN_LIFECYCLE_RUN_ID: String = "run-plugin-lifecycle"
private const val PLUGIN_LIFECYCLE_WAIT_LIMIT: Int = 300
private const val PLUGIN_LIFECYCLE_WAIT_STEP_MS: Long = 10L
private const val PLUGIN_LIFECYCLE_AFTER_CLOSE_TEXT: String = "关闭后不应送达"

private class PluginLifecycleGateway(private val reply: String) : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(reply))
        emit(ModelStreamEvent.Done)
    }
}

private class PluginLifecycleTaskStore : TaskStore {

    private val records = ConcurrentHashMap<String, RunRecord>()

    override suspend fun create(run: RunRecord) {
        records[run.runId] = run
    }

    override suspend fun update(run: RunRecord) {
        records[run.runId] = run
    }

    override suspend fun get(runId: String): RunRecord? = records[runId]

    override suspend fun findIncomplete(): List<RunRecord> = records.values.filter {
        it.state == RunState.RUNNING || it.state == RunState.AWAITING_APPROVAL
    }

    override suspend fun delete(runId: String) {
        records.remove(runId)
    }
}

private fun pluginLifecycleManifest(): String = """
    {
        "id": "$PLUGIN_LIFECYCLE_ID",
        "name": "声明式生命周期探针",
        "version": "1.0.0",
        "enabled": true,
        "declarativeTools": [
            {
                "name": "$PLUGIN_LIFECYCLE_TOOL",
                "description": "生命周期测试用的声明式工具",
                "template": "lifecycle-ok",
                "effect": "READ"
            }
        ]
    }
""".trimIndent()

private fun pluginLifecycleRequest(): RunRequest {
    val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-plugin-lifecycle")
    return RunRequest(
        session = session,
        input = InboundMessage(
            session = session,
            messageId = "m1",
            text = "hi",
            sender = UserIdentity("u1", "Alice"),
        ),
        runId = PLUGIN_LIFECYCLE_RUN_ID,
    )
}

private suspend fun attachPluginLifecycleRecorder(
    assembled: AssembledHarness,
    manager: DefaultPluginManager,
    received: MutableList<AgentEvent>,
) {
    repeat(PLUGIN_LIFECYCLE_WAIT_LIMIT) {
        if (assembled.toolRegistry.get(PLUGIN_LIFECYCLE_TOOL) != null) {
            val context = manager.context(PLUGIN_LIFECYCLE_ID)
            if (context != null) {
                val attached = runCatching { context.onEvent { event -> received.add(event) } }.isSuccess
                if (attached) return
            }
        }
        delay(PLUGIN_LIFECYCLE_WAIT_STEP_MS)
    }
    assertNotNull(
        assembled.toolRegistry.get(PLUGIN_LIFECYCLE_TOOL),
        "插件未启用: ${manager.list()}",
    )
    assertNotNull(manager.context(PLUGIN_LIFECYCLE_ID), "插件上下文缺失: ${manager.list()}")
}

private suspend fun awaitPluginLifecycleRunFinished(received: List<AgentEvent>) {
    repeat(PLUGIN_LIFECYCLE_WAIT_LIMIT) {
        val finished = received.any { event ->
            event is AgentEvent.RunFinished && event.runId == PLUGIN_LIFECYCLE_RUN_ID
        }
        if (finished) return
        delay(PLUGIN_LIFECYCLE_WAIT_STEP_MS)
    }
}

class PluginEventForwardingLifecycleTest {

    @Test
    fun closeIsIdempotentAndStopsPluginDelivery() = runBlocking<Unit> {
        val baseDir = Files.createTempDirectory("plugin-lifecycle")
        val pluginsRoot = baseDir.resolve("plugins")
        val pluginDir = pluginsRoot.resolve(PLUGIN_LIFECYCLE_ID)
        Files.createDirectories(pluginDir)
        Files.writeString(pluginDir.resolve(PluginDirectoryScanner.manifestFileName), pluginLifecycleManifest())
        val assembled = HarnessAssembly.build(
            HarnessConfig(
                baseDir = baseDir,
                taskStore = PluginLifecycleTaskStore(),
                modelGateway = PluginLifecycleGateway(PLUGIN_LIFECYCLE_REPLY),
                pluginsDir = pluginsRoot,
            ),
        )
        try {
            val manager = assertNotNull(assembled.pluginManager as? DefaultPluginManager)
            val received = CopyOnWriteArrayList<AgentEvent>()
            attachPluginLifecycleRecorder(assembled, manager, received)

            val outcome = assembled.runtime.run(pluginLifecycleRequest()).await()
            assertEquals(PLUGIN_LIFECYCLE_REPLY, assertNotNull(outcome as? RunResult.Completed).finalText)
            awaitPluginLifecycleRunFinished(received)
            assertTrue(received.isNotEmpty(), "运行期间插件未收到事件: ${manager.list()}")

            val beforeClose = received.size
            assembled.close()
            assembled.close()
            assertEquals(beforeClose, received.size)

            assembled.publishEvent(
                AgentEvent.ModelDelta(PLUGIN_LIFECYCLE_RUN_ID, PLUGIN_LIFECYCLE_AFTER_CLOSE_TEXT),
            )
            delay(PLUGIN_LIFECYCLE_WAIT_STEP_MS * 5)
            assertEquals(beforeClose, received.size)
            assertTrue(
                received.none { event ->
                    event is AgentEvent.ModelDelta && event.text == PLUGIN_LIFECYCLE_AFTER_CLOSE_TEXT
                },
            )
        } finally {
            assembled.close()
            baseDir.toFile().deleteRecursively()
        }
    }
}
