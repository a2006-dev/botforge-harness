package com.botforge.harness.tools

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SubagentEvent
import com.botforge.harness.core.SubagentInfo
import com.botforge.harness.core.SubagentManager
import com.botforge.harness.core.SubagentRequest
import com.botforge.harness.core.SubagentResult
import com.botforge.harness.core.SubagentState
import com.botforge.harness.core.SubagentStopReason
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.UserIdentity
import com.botforge.harness.core.subagent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class HangingRuntime(
    private val requests: MutableList<RunRequest>,
    private val cancelled: MutableList<String>,
) : AgentRuntime {
    override fun run(request: RunRequest): RunHandle {
        requests += request
        return object : RunHandle {
            override val runId: String = request.runId
            override val job: Job = Job()
            override suspend fun await(): RunResult = awaitCancellation()
        }
    }

    override suspend fun cancel(runId: String): Boolean = cancelled.add(runId)

    override fun observe(runId: String): Flow<AgentEvent> = emptyFlow()
}

private class ScriptedSubagentManager : SubagentManager {
    var spawnResult: SubagentResult = SubagentResult.Running("h-1")
    var cancelResult: Boolean = true
    val requests: MutableList<SubagentRequest> = mutableListOf()
    val parents: MutableList<SessionKey> = mutableListOf()
    val infos: MutableList<SubagentInfo> = mutableListOf()

    override suspend fun spawn(request: SubagentRequest, parent: SessionKey, ctx: ToolContext): SubagentResult {
        requests += request
        parents += parent
        return spawnResult
    }

    override fun list(): List<SubagentInfo> = infos

    override suspend fun cancel(handle: String): Boolean = cancelResult

    override fun observe(handle: String): Flow<SubagentEvent> = emptyFlow()
}

class DefaultSubagentManagerTest {

    private val parent = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")
    private val ctx = ToolContext(parent, "run-1", UserIdentity("u-1", "User"))
    private val requests: MutableList<RunRequest> = mutableListOf()
    private val cancelled: MutableList<String> = mutableListOf()

    private fun newManager(
        scope: CoroutineScope,
        ids: List<String>,
        limit: Int = DefaultSubagentManager.DEFAULT_LIMIT,
        clock: () -> Long = { 1L },
    ): DefaultSubagentManager {
        val handles = ids.iterator()
        return DefaultSubagentManager(
            runtimeFactory = { _, _, _ -> HangingRuntime(requests, cancelled) },
            limit = limit,
            clock = clock,
            idFactory = { handles.next() },
            scope = scope,
        )
    }

    @Test
    fun spawnDerivesChildSessionAndRejectsBeyondLimitAndDepth() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val limited = newManager(scope, listOf("h-1", "h-2"), limit = 1)
            val request = SubagentRequest(task = "do it", maxTurns = 5)
            assertEquals(SubagentResult.Running("h-1"), limited.spawn(request, parent, ctx))
            val child = parent.subagent("h-1")
            assertEquals("chat-1#subagent/h-1", child.chatId)
            val run = requests.single()
            assertEquals(child, run.session)
            assertEquals("h-1", run.runId)
            assertEquals("h-1", run.input.messageId)
            assertEquals("do it", run.input.text)
            assertEquals(ctx.caller, run.input.sender)
            assertEquals(5, run.maxTurns)
            assertEquals(
                SubagentResult.Failed("子代理已满 1", SubagentStopReason.ABORTED),
                limited.spawn(SubagentRequest(task = "two"), parent, ctx),
            )
            assertEquals(listOf(SubagentInfo("h-1", child, "do it", SubagentState.RUNNING, 1L)), limited.list())
            assertEquals(1, requests.size)

            val nested = newManager(scope, listOf("unused"))
            assertEquals(1, nested.depthOf(child))
            assertEquals(
                SubagentResult.Failed("子代理层级已达上限 1", SubagentStopReason.ABORTED),
                nested.spawn(SubagentRequest(task = "deep"), child, ctx),
            )
            assertTrue(nested.list().isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun listOrdersByClockThenHandleAndCancelFlipsRunningHandlesOnly() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val clocks = listOf(5L, 3L, 3L).iterator()
            val manager = newManager(scope, listOf("z-1", "b-2", "a-3"), clock = { clocks.next() })
            listOf("first", "second", "third").forEach { task ->
                assertTrue(manager.spawn(SubagentRequest(task = task), parent, ctx) is SubagentResult.Running)
            }
            assertEquals(listOf("a-3", "b-2", "z-1"), manager.list().map { it.handle })
            assertEquals(listOf(3L, 3L, 5L), manager.list().map { it.startedAt })
            assertFalse(manager.cancel("missing"))
            assertTrue(manager.cancel("b-2"))
            assertFalse(manager.cancel("b-2"))
            assertEquals(listOf("b-2"), cancelled)
            assertEquals(
                listOf(SubagentState.RUNNING, SubagentState.CANCELLED, SubagentState.RUNNING),
                manager.list().map { it.state },
            )
        } finally {
            scope.cancel()
        }
    }
}

class SubagentToolsTest {

    private val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")
    private val ctx = ToolContext(session, "run-1", UserIdentity("u-1", "User"))

    private fun call(vararg pairs: Pair<String, JsonPrimitive>) =
        ToolCall(callId = "c1", name = "probe", arguments = JsonObject(pairs.toMap()))

    @Test
    fun specsAndSchemaValidationMatchDeclaredShape() {
        val manager = ScriptedSubagentManager()
        val spawn = SubagentTool(manager)
        assertEquals("spawn_subagent", spawn.spec.name)
        assertEquals("为指定任务启动一个子代理，子代理在独立的子会话中执行并可后台运行，不阻塞当前对话。", spawn.spec.description)
        assertEquals(ToolEffect.WRITE, spawn.spec.effect)
        assertFalse(spawn.spec.concurrencySafe)
        assertEquals(setOf("task", "background", "max_turns"), spawn.spec.parameters.properties.keys)
        assertEquals(setOf("task"), spawn.spec.parameters.required)
        assertFalse(spawn.validate(ToolCall("c1", "spawn_subagent")).isOk)
        assertFalse(spawn.validate(call("task" to JsonPrimitive("t"), "extra" to JsonPrimitive("x"))).isOk)
        assertTrue(spawn.validate(call("task" to JsonPrimitive("t"))).isOk)

        val list = SubagentListTool(manager)
        assertEquals("list_subagents", list.spec.name)
        assertEquals("列出当前所有子代理及其状态和任务摘要。", list.spec.description)
        assertEquals(ToolEffect.READ, list.spec.effect)
        assertTrue(list.spec.concurrencySafe)
        assertTrue(list.spec.parameters.properties.isEmpty())
        assertTrue(list.validate(call("anything" to JsonPrimitive("x"))).isOk)

        val cancel = SubagentCancelTool(manager)
        assertEquals("cancel_subagent", cancel.spec.name)
        assertEquals("取消一个运行中的子代理，需要提供子代理句柄 handle。", cancel.spec.description)
        assertEquals(ToolEffect.WRITE, cancel.spec.effect)
        assertFalse(cancel.spec.concurrencySafe)
        assertEquals(setOf("handle"), cancel.spec.parameters.properties.keys)
        assertEquals(setOf("handle"), cancel.spec.parameters.required)
        assertFalse(cancel.validate(ToolCall("c1", "cancel_subagent")).isOk)
        assertTrue(cancel.validate(call("handle" to JsonPrimitive("h-1"))).isOk)
    }

    @Test
    fun spawnToolRejectsBlankTaskAndMapsManagerResults() = runBlocking {
        val manager = ScriptedSubagentManager()
        val tool = SubagentTool(manager)
        assertEquals(ToolResult.Failure("c1", "缺少参数 task"), tool.execute(ToolCall("c1", "spawn_subagent"), ctx).first())
        assertEquals(ToolResult.Failure("c1", "缺少参数 task"), tool.execute(call("task" to JsonPrimitive("  ")), ctx).first())
        assertTrue(manager.requests.isEmpty())

        val running = tool.execute(call("task" to JsonPrimitive("  work  ")), ctx).first()
        assertEquals(ToolResult.Success("c1", "subagent started: h-1"), running)
        val sent = manager.requests.single()
        assertEquals("work", sent.task)
        assertTrue(sent.background)
        assertEquals(8, sent.maxTurns)
        assertEquals(session, manager.parents.single())

        manager.spawnResult = SubagentResult.Completed("done")
        assertEquals(ToolResult.Success("c1", "done"), tool.execute(call("task" to JsonPrimitive("t")), ctx).first())
        manager.spawnResult = SubagentResult.Failed("boom", SubagentStopReason.ERROR)
        assertEquals(ToolResult.Failure("c1", "boom"), tool.execute(call("task" to JsonPrimitive("t")), ctx).first())

        manager.spawnResult = SubagentResult.Running("h-1")
        val explicit = call("task" to JsonPrimitive("t"), "background" to JsonPrimitive(false), "max_turns" to JsonPrimitive(2))
        tool.execute(explicit, ctx).first()
        assertFalse(manager.requests.last().background)
        assertEquals(2, manager.requests.last().maxTurns)
    }

    @Test
    fun listAndCancelToolsFormatManagerState() = runBlocking {
        val manager = ScriptedSubagentManager()
        val list = SubagentListTool(manager)
        assertEquals(ToolResult.Success("c1", "没有子代理"), list.execute(ToolCall("c1", "list_subagents"), ctx).first())
        manager.infos += SubagentInfo("h-1", session.subagent("h-1"), "a".repeat(120), SubagentState.RUNNING, 10L)
        manager.infos += SubagentInfo("h-2", session, "short", SubagentState.COMPLETED, 20L)
        val expected = "h-1 | RUNNING | ${"a".repeat(80)}\nh-2 | COMPLETED | short"
        assertEquals(ToolResult.Success("c1", expected), list.execute(ToolCall("c1", "list_subagents"), ctx).first())

        val cancel = SubagentCancelTool(manager)
        assertEquals(ToolResult.Failure("c1", "缺少参数 handle"), cancel.execute(ToolCall("c1", "cancel_subagent"), ctx).first())
        assertEquals(ToolResult.Failure("c1", "缺少参数 handle"), cancel.execute(call("handle" to JsonPrimitive(" ")), ctx).first())
        assertEquals(ToolResult.Success("c1", "已取消子代理 h-1"), cancel.execute(call("handle" to JsonPrimitive("h-1")), ctx).first())
        manager.cancelResult = false
        assertEquals(ToolResult.Failure("c1", "未找到运行中的子代理 h-1"), cancel.execute(call("handle" to JsonPrimitive("h-1")), ctx).first())
    }
}
