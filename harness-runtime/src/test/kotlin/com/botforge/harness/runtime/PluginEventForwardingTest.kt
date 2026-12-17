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

private const val PLUGIN_FORWARD_ID: String = "declarative-probe"
private const val PLUGIN_FORWARD_TOOL: String = "declarative.probe"
private const val PLUGIN_FORWARD_REPLY: String = "插件转发回复"
private const val PLUGIN_FORWARD_RUN_ID: String = "run-plugin-forwarding"
private const val PLUGIN_FORWARD_RUN_EVENTS: Int = 4
private const val PLUGIN_FORWARD_WAIT_LIMIT: Int = 300
private const val PLUGIN_FORWARD_WAIT_STEP_MS: Long = 10L
private const val PLUGIN_FORWARD_BEFORE_CLOSE_TEXT: String = "关闭前手动发布"
private const val PLUGIN_FORWARD_AFTER_CLOSE_TEXT: String = "关闭后不应送达"

private class PluginForwardGateway(private val reply: String) : ModelGateway {
    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        emit(ModelStreamEvent.TextDelta(reply))
        emit(ModelStreamEvent.Done)
    }
}

private class PluginForwardTaskStore : TaskStore {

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

private fun pluginForwardManifest(): String = """
    {
        "id": "$PLUGIN_FORWARD_ID",
        "name": "声明式事件探针",
        "version": "1.0.0",
        "enabled": true,
        "declarativeTools": [
            {
                "name": "$PLUGIN_FORWARD_TOOL",
                "description": "事件转发测试用的声明式工具",
                "template": "probe-ok",
                "effect": "READ"
            }
        ]
    }
""".trimIndent()

private fun pluginForwardRequest(): RunRequest {
    val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-plugin-forwarding")
    return RunRequest(
        session = session,
        input = InboundMessage(
            session = session,
            messageId = "m1",
            text = "hi",
            sender = UserIdentity("u1", "Alice"),
        ),
        runId = PLUGIN_FORWARD_RUN_ID,
    )
}

private suspend fun attachPluginForwardRecorder(
    assembled: AssembledHarness,
    manager: DefaultPluginManager,
    received: MutableList<AgentEvent>,
) {
    repeat(PLUGIN_FORWARD_WAIT_LIMIT) {
        if (assembled.toolRegistry.get(PLUGIN_FORWARD_TOOL) != null) {
            val context = manager.context(PLUGIN_FORWARD_ID)
            if (context != null) {
                val attached = runCatching { context.onEvent { event -> received.add(event) } }.isSuccess
                if (attached) return
            }
        }
        delay(PLUGIN_FORWARD_WAIT_STEP_MS)
    }
    assertNotNull(
        assembled.toolRegistry.get(PLUGIN_FORWARD_TOOL),
        "插件未启用: ${manager.list()}",
    )
    assertNotNull(manager.context(PLUGIN_FORWARD_ID), "插件上下文缺失: ${manager.list()}")
}

private suspend fun awaitPluginForwardEvents(received: List<AgentEvent>, expected: Int) {
    repeat(PLUGIN_FORWARD_WAIT_LIMIT) {
        if (received.size >= expected) return
        delay(PLUGIN_FORWARD_WAIT_STEP_MS)
    }
}

class PluginEventForwardingTest {

    @Test
    fun runtimeEventsReachPluginExactlyOnceAndStopAfterClose() = runBlocking<Unit> {
        val baseDir = Files.createTempDirectory("plugin-forwarding")
        val pluginsRoot = baseDir.resolve("plugins")
        val pluginDir = pluginsRoot.resolve(PLUGIN_FORWARD_ID)
        Files.createDirectories(pluginDir)
        Files.writeString(pluginDir.resolve(PluginDirectoryScanner.manifestFileName), pluginForwardManifest())
        val assembled = HarnessAssembly.build(
            HarnessConfig(
                baseDir = baseDir,
                taskStore = PluginForwardTaskStore(),
                modelGateway = PluginForwardGateway(PLUGIN_FORWARD_REPLY),
                pluginsDir = pluginsRoot,
            ),
        )
        try {
            val manager = assertNotNull(assembled.pluginManager as? DefaultPluginManager)
            val received = CopyOnWriteArrayList<AgentEvent>()
            attachPluginForwardRecorder(assembled, manager, received)

            val outcome = assembled.runtime.run(pluginForwardRequest()).await()
            assertEquals(PLUGIN_FORWARD_REPLY, assertNotNull(outcome as? RunResult.Completed).finalText)
            awaitPluginForwardEvents(received, PLUGIN_FORWARD_RUN_EVENTS)

            assertEquals(
                1,
                received.filterIsInstance<AgentEvent.RunStarted>()
                    .count { event -> event.runId == PLUGIN_FORWARD_RUN_ID },
            )
            assertEquals(
                1,
                received.filterIsInstance<AgentEvent.ModelDelta>()
                    .count { event -> event.runId == PLUGIN_FORWARD_RUN_ID && event.text == PLUGIN_FORWARD_REPLY },
            )
            assertEquals(
                1,
                received.filterIsInstance<AgentEvent.MessageProduced>()
                    .count { event -> event.runId == PLUGIN_FORWARD_RUN_ID && event.text == PLUGIN_FORWARD_REPLY },
            )
            assertEquals(
                1,
                received.filterIsInstance<AgentEvent.RunFinished>()
                    .count { event -> event.runId == PLUGIN_FORWARD_RUN_ID },
            )
            assertEquals(PLUGIN_FORWARD_RUN_EVENTS, received.size)

            assembled.publishEvent(
                AgentEvent.ModelDelta(PLUGIN_FORWARD_RUN_ID, PLUGIN_FORWARD_BEFORE_CLOSE_TEXT),
            )
            assertEquals(PLUGIN_FORWARD_RUN_EVENTS + 1, received.size)

            assembled.close()
            val bus = assertNotNull(manager.eventBus())
            assertEquals(0, bus.subscriberCount())

            assembled.publishEvent(
                AgentEvent.ModelDelta(PLUGIN_FORWARD_RUN_ID, PLUGIN_FORWARD_AFTER_CLOSE_TEXT),
            )
            delay(PLUGIN_FORWARD_WAIT_STEP_MS * 5)
            assertEquals(PLUGIN_FORWARD_RUN_EVENTS + 1, received.size)
            assertTrue(
                received.none { event ->
                    event is AgentEvent.ModelDelta && event.text == PLUGIN_FORWARD_AFTER_CLOSE_TEXT
                },
            )
        } finally {
            assembled.close()
            baseDir.toFile().deleteRecursively()
        }
    }
}
