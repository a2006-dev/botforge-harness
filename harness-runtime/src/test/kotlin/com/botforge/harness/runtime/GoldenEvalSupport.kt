package com.botforge.harness.runtime

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SpillStore
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.TurnState
import com.botforge.harness.core.Validation
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val GOLDEN_ECHO_TOOL: String = "echo"
internal const val GOLDEN_FAIL_ONCE_TOOL: String = "fail_once"
internal const val GOLDEN_CATEGORY_CANCELLATION: String = "cancellation"
internal const val GOLDEN_CATEGORY_IDEMPOTENCY: String = "idempotency"
internal const val GOLDEN_BUDGET_USAGE_INPUT_TOKENS: Int = 10
internal const val GOLDEN_BUDGET_USAGE_OUTPUT_TOKENS: Int = 50

internal data class GoldenScriptStep(
    val kind: String,
    val text: String,
    val name: String,
    val callId: String,
    val args: JsonObject,
    val batch: String,
)

internal data class GoldenExpectation(
    val result: String,
    val finalText: String?,
    val toolExecutions: Int?,
    val stateSequence: List<String>?,
    val memoryIds: List<String>?,
    val errorContains: String? = null,
    val maxOutputTokensPerRun: Int? = null,
    val replaySplitAfterSeq: Long? = null,
    val supersededMemoryIds: List<String> = emptyList(),
)

internal data class GoldenTask(
    val id: String,
    val category: String,
    val input: String,
    val steps: List<GoldenScriptStep>,
    val expect: GoldenExpectation,
)

internal fun JsonObject.goldenString(key: String): String? =
    (this[key] as? JsonPrimitive)?.content

internal fun parseGoldenScript(element: JsonElement?): List<GoldenScriptStep> {
    val array = element as? JsonArray ?: return emptyList()
    return array.map { item ->
        val obj = item as? JsonObject ?: JsonObject(emptyMap())
        GoldenScriptStep(
            kind = obj.goldenString("kind") ?: "text",
            text = obj.goldenString("text") ?: "",
            name = obj.goldenString("name") ?: "",
            callId = obj.goldenString("callId") ?: "",
            args = obj["args"] as? JsonObject ?: JsonObject(emptyMap()),
            batch = obj.goldenString("batch") ?: "",
        )
    }
}

internal fun parseGoldenExpectation(element: JsonElement?): GoldenExpectation {
    val obj = element as? JsonObject ?: JsonObject(emptyMap())
    return GoldenExpectation(
        result = obj.goldenString("result") ?: "",
        finalText = obj.goldenString("finalText"),
        toolExecutions = obj.goldenString("toolExecutions")?.toIntOrNull(),
        stateSequence = (obj["stateSequence"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content },
        memoryIds = (obj["memoryIds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content },
        errorContains = obj.goldenString("errorContains"),
        maxOutputTokensPerRun = obj.goldenString("maxOutputTokensPerRun")?.toIntOrNull(),
        replaySplitAfterSeq = obj.goldenString("replaySplitAfterSeq")?.toLongOrNull(),
        supersededMemoryIds = (obj["supersededMemoryIds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
            ?: emptyList(),
    )
}

internal fun containsTurnStateSubsequence(actual: List<TurnState>, expected: List<TurnState>): Boolean {
    var index = 0
    for (state in actual) {
        if (index < expected.size && state == expected[index]) index += 1
    }
    return index == expected.size
}

internal class GoldenScriptedGateway(
    private val steps: List<GoldenScriptStep>,
    private val cancelAfterFirstText: Boolean,
    private val usage: Pair<Int, Int>? = null,
) : ModelGateway {

    private val lock = Any()

    private var cursor: Int = 0

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        val reported = usage
        if (reported != null) emit(ModelStreamEvent.Usage(reported.first, reported.second))
        for (step in nextGroup()) {
            if (step.kind == "tool") {
                emit(ModelStreamEvent.ToolCallComplete(ToolCall(step.callId, step.name, step.args)))
            } else {
                emit(ModelStreamEvent.TextDelta(step.text))
                if (cancelAfterFirstText) awaitCancellation()
            }
        }
        emit(ModelStreamEvent.Done)
    }

    private fun nextGroup(): List<GoldenScriptStep> = synchronized(lock) {
        val remaining = steps.drop(cursor)
        if (remaining.isEmpty()) {
            emptyList()
        } else {
            val first = remaining.first()
            val group = if (first.kind == "tool" && first.batch.isNotEmpty()) {
                remaining.takeWhile { it.kind == "tool" && it.batch == first.batch }
            } else {
                listOf(first)
            }
            cursor += group.size
            group
        }
    }
}

internal class GoldenEchoExecutor(private val counter: AtomicInteger) : ToolExecutor {

    override val spec: ToolSpec =
        ToolSpec(name = GOLDEN_ECHO_TOOL, description = "echo the x argument", parameters = JsonSchema.empty)

    override fun validate(call: ToolCall): Validation {
        val x = call.argumentInt("x")
        return if (x != null && x < 0) Validation.invalid("x must be non-negative") else Validation.OK
    }

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        counter.incrementAndGet()
        emit(ToolResult.Success(call.callId, call.argumentInt("x")?.toString() ?: ""))
    }
}

internal class GoldenFailOnceExecutor(private val counter: AtomicInteger) : ToolExecutor {

    override val spec: ToolSpec =
        ToolSpec(name = GOLDEN_FAIL_ONCE_TOOL, description = "fails on the first call", parameters = JsonSchema.empty)

    private val attempts = AtomicInteger(0)

    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        counter.incrementAndGet()
        if (attempts.getAndIncrement() == 0) {
            emit(ToolResult.Failure(call.callId, "first call always fails"))
        } else {
            emit(ToolResult.Success(call.callId, "recovered"))
        }
    }
}

internal class GoldenToolRegistry(private val executors: List<ToolExecutor>) : ToolRegistry {

    override fun register(spec: ToolSpec, executor: ToolExecutor): Unit = Unit

    override fun unregister(name: String): Unit = Unit

    override fun get(name: String): ToolExecutor? = executors.firstOrNull { it.spec.name == name }

    override fun list(): List<ToolSpec> = executors.map { it.spec }
}

internal class GoldenMemoryAdapter(
    private val injectedIds: List<String>,
    private val supersededIds: List<String> = emptyList(),
) : MemoryAdapter {

    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit

    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit

    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit

    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(
            renderedPrompt = "ctx",
            contextUsage = 0.0,
            injectedMemoryIds = injectedIds.filterNot { it in supersededIds },
        )

    override suspend fun extractMemories(session: SessionKey): Unit = Unit

    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)

    override suspend fun close(): Unit = Unit
}

internal class GoldenPolicyEngine : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

internal class GoldenApprovalService : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

internal class GoldenSpillStore : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}
