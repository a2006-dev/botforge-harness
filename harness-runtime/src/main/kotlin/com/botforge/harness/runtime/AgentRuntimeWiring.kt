package com.botforge.harness.runtime

import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.AgentEventSink
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ApprovalStore
import com.botforge.harness.core.DefaultSystemPromptBuilder
import com.botforge.harness.core.EventJournal
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.SkillRegistry
import com.botforge.harness.core.SpillStore
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.ToolExecutionLedger
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

object HarnessRuntime {

    fun create(
        modelGateway: ModelGateway,
        toolRegistry: ToolRegistry,
        policyEngine: PolicyEngine,
        approvalService: ApprovalService,
        memoryAdapter: MemoryAdapter,
        spillStore: SpillStore,
        contextManager: DefaultContextManager,
        tokenMeter: DefaultTokenMeter,
        resultPruner: DefaultToolResultPruner,
        sessionQueue: DefaultSessionQueue,
        sessionManager: DefaultSessionManager,
        systemPromptBuilder: DefaultSystemPromptBuilder,
        skillRegistry: SkillRegistry? = null,
        taskStore: TaskStore? = null,
        attachmentStore: AttachmentStore? = null,
        modelId: String = DefaultAgentRuntime.DEFAULT_MODEL_ID,
        temperature: Double? = null,
        maxOutputTokens: Int? = null,
        maxTurnsDefault: Int = DefaultAgentRuntime.DEFAULT_MAX_TURNS,
        toolTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_TOOL_TIMEOUT_MS,
        approvalTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_APPROVAL_TIMEOUT_MS,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        eventSink: AgentEventSink? = null,
        toolLedger: ToolExecutionLedger? = null,
        modelTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_MODEL_TIMEOUT_MS,
        modelContextWindow: Int = DefaultAgentRuntime.DEFAULT_MODEL_WINDOW,
        toolFilter: (List<ToolSpec>) -> List<ToolSpec> = { it },
        eventJournal: EventJournal? = null,
        traceSink: RunTraceSink? = null,
        maxInputTokensPerRun: Int = 0,
        maxOutputTokensPerRun: Int = 0,
        maxCostUsdPerRun: Double = 0.0,
    ): DefaultAgentRuntime = DefaultAgentRuntime(
        modelGateway = modelGateway,
        toolRegistry = toolRegistry,
        policyEngine = policyEngine,
        approvalService = approvalService,
        memoryAdapter = memoryAdapter,
        contextManager = contextManager,
        systemPromptBuilder = systemPromptBuilder,
        skillRegistry = skillRegistry,
        tokenMeter = tokenMeter,
        resultPruner = resultPruner,
        spillStore = spillStore,
        sessionQueue = sessionQueue,
        sessionManager = sessionManager,
        maxTurnsDefault = maxTurnsDefault,
        toolTimeoutMs = toolTimeoutMs,
        approvalTimeoutMs = approvalTimeoutMs,
        scope = scope,
        modelId = modelId,
        temperature = temperature,
        maxOutputTokens = maxOutputTokens,
        taskStore = taskStore,
        attachmentStore = attachmentStore,
        eventSink = eventSink,
        toolLedger = toolLedger,
        modelTimeoutMs = modelTimeoutMs,
        modelContextWindow = modelContextWindow,
        toolFilter = toolFilter,
        eventJournal = eventJournal,
        traceSink = traceSink,
        maxInputTokensPerRun = maxInputTokensPerRun,
        maxOutputTokensPerRun = maxOutputTokensPerRun,
        maxCostUsdPerRun = maxCostUsdPerRun,
    )

    fun scheduler(
        taskStore: TaskStore,
        runtimeProvider: () -> AgentRuntime,
        approvalTimeoutMs: Long = DefaultAgentRuntime.DEFAULT_APPROVAL_TIMEOUT_MS,
        toolLedger: ToolExecutionLedger? = null,
        approvalStore: ApprovalStore? = null,
    ): DefaultScheduler = DefaultScheduler(
        taskStore = taskStore,
        runtimeProvider = runtimeProvider,
        approvalTimeoutMs = approvalTimeoutMs,
        toolLedger = toolLedger,
        approvalStore = approvalStore,
    )
}
