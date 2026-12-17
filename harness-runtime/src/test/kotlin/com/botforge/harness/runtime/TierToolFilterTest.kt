package com.botforge.harness.runtime

import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.CompactionResult
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.JsonSchema
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SpillStore
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val TIER_FILTER_NORMAL_TOOL: String = "tier_filter_normal"
private const val TIER_FILTER_ROOT_TOOL: String = "tier_filter_root"
private const val TIER_FILTER_REPLY: String = "filtered reply"

private class TierFilterGateway : ModelGateway {
    val requests: MutableList<ModelRequest> = Collections.synchronizedList(mutableListOf<ModelRequest>())

    override fun complete(request: ModelRequest): Flow<ModelStreamEvent> = flow {
        requests.add(request)
        emit(ModelStreamEvent.TextDelta(TIER_FILTER_REPLY))
        emit(ModelStreamEvent.Done)
    }
}

private class TierFilterMemory : MemoryAdapter {
    override suspend fun appendUserMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendAssistantMessage(session: SessionKey, text: String, messageId: String): Unit = Unit
    override suspend fun appendToolMessage(session: SessionKey, callId: String, result: String): Unit = Unit
    override suspend fun buildContext(session: SessionKey, request: ContextRequest): ContextResult =
        ContextResult(renderedPrompt = "context", contextUsage = 0.0)
    override suspend fun extractMemories(session: SessionKey): Unit = Unit
    override suspend fun compact(session: SessionKey): CompactionResult =
        CompactionResult(session = session, compacted = false)
    override suspend fun close(): Unit = Unit
}

private class TierFilterExecutor(
    override val spec: ToolSpec,
) : ToolExecutor {
    override fun execute(call: ToolCall, ctx: ToolContext): Flow<ToolResult> = flow {
        emit(ToolResult.Success(call.callId, "ok"))
    }
}

private class TierFilterRegistry : ToolRegistry {
    private val entries: MutableMap<String, ToolExecutor> = LinkedHashMap()

    override fun register(spec: ToolSpec, executor: ToolExecutor) {
        entries[spec.name] = executor
    }

    override fun unregister(name: String) {
        entries.remove(name)
    }

    override fun get(name: String): ToolExecutor? = entries[name]

    override fun list(): List<ToolSpec> = entries.values.map { it.spec }
}

private class TierFilterPolicy : PolicyEngine {
    override suspend fun check(request: PolicyRequest): PolicyDecision = PolicyDecision.Allow
}

private class TierFilterApproval : ApprovalService {
    override suspend fun requestApproval(approval: ApprovalRequest, timeoutMs: Long): ApprovalResult =
        ApprovalResult.Unavailable
}

private class TierFilterSpill : SpillStore {
    override suspend fun spill(callId: String, content: String): String = ""
}

class TierToolFilterTest {

    @Test
    fun modelRequestOnlyExposesToolsAllowedByToolFilter() = runBlocking<Unit> {
        val registry = TierFilterRegistry()
        val normalSpec = ToolSpec(
            name = TIER_FILTER_NORMAL_TOOL,
            description = "normal tool",
            parameters = JsonSchema.empty,
            tier = PrivilegeTier.NORMAL,
        )
        val rootSpec = ToolSpec(
            name = TIER_FILTER_ROOT_TOOL,
            description = "root tool",
            parameters = JsonSchema.empty,
            tier = PrivilegeTier.ROOT,
        )
        registry.register(normalSpec, TierFilterExecutor(normalSpec))
        registry.register(rootSpec, TierFilterExecutor(rootSpec))
        val gateway = TierFilterGateway()
        val memory = TierFilterMemory()
        val runtime = DefaultAgentRuntime(
            modelGateway = gateway,
            toolRegistry = registry,
            policyEngine = TierFilterPolicy(),
            approvalService = TierFilterApproval(),
            memoryAdapter = memory,
            contextManager = DefaultContextManager(memory),
            systemPromptBuilder = DefaultSystemPromptBuilder(),
            tokenMeter = DefaultTokenMeter(),
            resultPruner = DefaultToolResultPruner(),
            spillStore = TierFilterSpill(),
            sessionQueue = DefaultSessionQueue(),
            sessionManager = DefaultSessionManager(),
            scope = this,
            toolFilter = { list -> list.filter { spec -> spec.tier == PrivilegeTier.NORMAL } },
        )
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-tier-filter")
        val handle = runtime.run(
            RunRequest(
                session = session,
                input = InboundMessage(
                    session = session,
                    messageId = "m1",
                    text = "hi",
                    sender = UserIdentity("u1", "Alice"),
                ),
            )
        )
        val outcome = assertNotNull(handle.await() as? RunResult.Completed)
        assertEquals(TIER_FILTER_REPLY, outcome.finalText)
        val request = assertNotNull(gateway.requests.firstOrNull())
        assertEquals(listOf(TIER_FILTER_NORMAL_TOOL), request.tools.map { it.name })
    }
}
