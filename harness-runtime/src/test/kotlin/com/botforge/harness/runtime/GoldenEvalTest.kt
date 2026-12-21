package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.InMemoryToolExecutionLedger
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.TurnState
import com.botforge.harness.core.UserIdentity
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

private const val GOLDEN_FILE_NAME: String = "golden_tasks.jsonl"
private const val GOLDEN_DIR_NAME: String = "eval"
private const val GOLDEN_MIN_TASKS: Int = 24
private const val GOLDEN_MIN_PER_CATEGORY: Int = 3
private const val GOLDEN_CANCEL_TIMEOUT_MS: Long = 10_000L
private const val GOLDEN_MAX_PARENT_DEPTH: Int = 4

private val GOLDEN_CATEGORIES: List<String> = listOf(
    "single_turn_qa",
    "tool_chain",
    "error_recovery",
    "cancellation",
    "loop_detection",
    "memory_injected",
    "idempotency",
)

private data class GoldenRun(
    val result: RunResult,
    val events: List<AgentEvent>,
    val executions: Int,
)

class GoldenEvalTest {

    @Test
    fun goldenSuiteCoversAllCategories() = runBlocking<Unit> {
        val tasks = loadGoldenTasks()
        assertTrue(tasks.size >= GOLDEN_MIN_TASKS, "expected at least $GOLDEN_MIN_TASKS tasks, found ${tasks.size}")
        for (category in GOLDEN_CATEGORIES) {
            val count = tasks.count { it.category == category }
            assertTrue(
                count >= GOLDEN_MIN_PER_CATEGORY,
                "category $category has $count tasks, expected at least $GOLDEN_MIN_PER_CATEGORY",
            )
        }
        for (task in tasks) {
            val run = runGoldenTask(task, this)
            val label = "${task.id} (${task.category})"
            when (task.expect.result) {
                "completed" -> assertEquals(
                    task.expect.finalText,
                    assertNotNull(run.result as? RunResult.Completed, "$label expected Completed but was ${run.result}").finalText,
                    "$label final text mismatch",
                )
                "cancelled" -> assertNotNull(run.result as? RunResult.Cancelled, "$label expected Cancelled but was ${run.result}")
                "failed" -> assertNotNull(run.result as? RunResult.Failed, "$label expected Failed but was ${run.result}")
                else -> fail("$label has unknown expected result ${task.expect.result}")
            }
            val expectedExecutions = task.expect.toolExecutions
            if (expectedExecutions != null) {
                assertEquals(expectedExecutions, run.executions, "$label tool execution count mismatch")
            }
            val expectedStates = task.expect.stateSequence
            if (expectedStates != null) {
                val expected = expectedStates.map { name ->
                    TurnState.values().firstOrNull { it.name == name } ?: fail("$label has unknown state $name")
                }
                val actual = run.events.filterIsInstance<AgentEvent.StateChanged>().map { it.state }
                assertTrue(
                    containsTurnStateSubsequence(actual, expected),
                    "$label state sequence $actual does not contain $expected in order",
                )
                assertEquals(expected.last(), actual.lastOrNull(), "$label final state mismatch, observed $actual")
            }
            val expectedMemoryIds = task.expect.memoryIds
            if (expectedMemoryIds != null) {
                val injected = assertNotNull(
                    run.events.filterIsInstance<AgentEvent.MemoryInjected>().firstOrNull(),
                    "$label expected a MemoryInjected event",
                )
                assertEquals(expectedMemoryIds, injected.memoryIds, "$label injected memory ids mismatch")
            }
        }
    }
}

private suspend fun runGoldenTask(task: GoldenTask, scope: CoroutineScope): GoldenRun {
    val counter = AtomicInteger(0)
    val executors = listOf(GoldenEchoExecutor(counter), GoldenFailOnceExecutor(counter))
    val memory = GoldenMemoryAdapter(task.expect.memoryIds ?: emptyList())
    val cancelAfterText = task.category == GOLDEN_CATEGORY_CANCELLATION
    val runtime = DefaultAgentRuntime(
        modelGateway = GoldenScriptedGateway(task.steps, cancelAfterText),
        toolRegistry = GoldenToolRegistry(executors),
        policyEngine = GoldenPolicyEngine(),
        approvalService = GoldenApprovalService(),
        memoryAdapter = memory,
        contextManager = DefaultContextManager(memory),
        systemPromptBuilder = DefaultSystemPromptBuilder(),
        tokenMeter = DefaultTokenMeter(),
        resultPruner = DefaultToolResultPruner(),
        spillStore = GoldenSpillStore(),
        sessionQueue = DefaultSessionQueue(),
        sessionManager = DefaultSessionManager(),
        scope = scope,
        toolLedger = if (task.category == GOLDEN_CATEGORY_IDEMPOTENCY) InMemoryToolExecutionLedger() else null,
    )
    val session = SessionKey("eval", "bot-golden", ChatType.PRIVATE, "golden-" + task.id)
    val request = RunRequest(
        session = session,
        input = InboundMessage(
            session = session,
            messageId = "m-" + task.id,
            text = task.input,
            sender = UserIdentity("u-golden", "Golden Runner"),
        ),
    )
    val handle = runtime.run(request)
    val events = mutableListOf<AgentEvent>()
    val firstDelta = CompletableDeferred<Unit>()
    val finished = CompletableDeferred<Unit>()
    val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        runtime.observe(handle.runId).collect { event ->
            events += event
            if (event is AgentEvent.ModelDelta && !firstDelta.isCompleted) firstDelta.complete(Unit)
            if (event is AgentEvent.RunFinished) finished.complete(Unit)
        }
    }
    if (cancelAfterText) {
        withTimeout(GOLDEN_CANCEL_TIMEOUT_MS) { firstDelta.await() }
        assertTrue(runtime.cancel(handle.runId), "${task.id} cancel returned false")
    }
    val outcome = handle.await()
    finished.await()
    collector.cancel()
    return GoldenRun(outcome, events.toList(), counter.get())
}

private fun loadGoldenTasks(): List<GoldenTask> {
    val file = goldenTaskFile()
    return Files.readAllLines(file)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { line ->
            val obj = Json.parseToJsonElement(line) as? JsonObject
                ?: fail("golden task line is not a JSON object: $line")
            GoldenTask(
                id = obj.goldenString("id") ?: fail("golden task missing id: $line"),
                category = obj.goldenString("category") ?: fail("golden task missing category: $line"),
                input = obj.goldenString("input") ?: "",
                steps = parseGoldenScript(obj["script"]),
                expect = parseGoldenExpectation(obj["expect"]),
            )
        }
}

private fun goldenTaskFile(): Path {
    val direct = Paths.get(GOLDEN_DIR_NAME, GOLDEN_FILE_NAME)
    if (Files.isRegularFile(direct)) return direct
    val sibling = Paths.get("..", GOLDEN_DIR_NAME, GOLDEN_FILE_NAME)
    if (Files.isRegularFile(sibling)) return sibling
    var cursor: Path? = Paths.get("").toAbsolutePath()
    var depth = 0
    while (cursor != null && depth <= GOLDEN_MAX_PARENT_DEPTH) {
        val candidate = cursor.resolve(GOLDEN_DIR_NAME).resolve(GOLDEN_FILE_NAME)
        if (Files.isRegularFile(candidate)) return candidate
        cursor = cursor.parent
        depth += 1
    }
    fail(
        "could not locate $GOLDEN_DIR_NAME/$GOLDEN_FILE_NAME from " +
            "${Paths.get("").toAbsolutePath()} (looked in $GOLDEN_DIR_NAME, .., and up to " +
            "$GOLDEN_MAX_PARENT_DEPTH parent directories)",
    )
}
