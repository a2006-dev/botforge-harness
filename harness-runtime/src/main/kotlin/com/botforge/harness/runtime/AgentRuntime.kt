package com.botforge.harness.runtime

import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.AgentEventSink
import com.botforge.harness.core.AgentRuntime
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalService
import com.botforge.harness.core.ChatMessage
import com.botforge.harness.core.ContextRequest
import com.botforge.harness.core.ContextResult
import com.botforge.harness.core.DEFAULT_MAX_RESULT_CHARS
import com.botforge.harness.core.EventJournal
import com.botforge.harness.core.HarnessEventEnvelope
import com.botforge.harness.core.MemoryAdapter
import com.botforge.harness.core.ModelGateway
import com.botforge.harness.core.ModelRequest
import com.botforge.harness.core.ModelStreamEvent
import com.botforge.harness.core.PolicyDecision
import com.botforge.harness.core.PolicyEngine
import com.botforge.harness.core.PolicyRequest
import com.botforge.harness.core.PromptContext
import com.botforge.harness.core.RunHandle
import com.botforge.harness.core.RunRecord
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.RunState as CoreRunState
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.SessionManager
import com.botforge.harness.core.SessionQueue
import com.botforge.harness.core.Skill
import com.botforge.harness.core.SkillRegistry
import com.botforge.harness.core.SpillStore
import com.botforge.harness.core.SystemPromptBuilder
import com.botforge.harness.core.TaskStore
import com.botforge.harness.core.TokenMeasurement
import com.botforge.harness.core.TokenMeter
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolContext
import com.botforge.harness.core.ToolExecutionLedger
import com.botforge.harness.core.ToolExecutor
import com.botforge.harness.core.ToolLedgerEntry
import com.botforge.harness.core.ToolLedgerState
import com.botforge.harness.core.ToolRegistry
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.ToolResultPruner
import com.botforge.harness.core.ToolSpec
import com.botforge.harness.core.TurnState
import com.botforge.harness.core.Usage
import com.botforge.harness.core.UserIdentity
import com.botforge.harness.core.canonicalArgsHash
import com.botforge.harness.core.contentOrNull
import com.botforge.harness.core.idempotencyKey
import com.botforge.harness.core.isTerminal
import com.botforge.harness.core.rejectReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DefaultAgentRuntime(
    private val modelGateway: ModelGateway,
    private val toolRegistry: ToolRegistry,
    private val policyEngine: PolicyEngine,
    private val approvalService: ApprovalService,
    private val memoryAdapter: MemoryAdapter,
    private val contextManager: DefaultContextManager,
    private val systemPromptBuilder: SystemPromptBuilder,
    private val skillRegistry: SkillRegistry? = null,
    private val tokenMeter: TokenMeter,
    private val resultPruner: ToolResultPruner,
    private val spillStore: SpillStore,
    private val sessionQueue: SessionQueue,
    private val sessionManager: SessionManager,
    private val maxTurnsDefault: Int = DEFAULT_MAX_TURNS,
    private val toolTimeoutMs: Long = DEFAULT_TOOL_TIMEOUT_MS,
    private val approvalTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val modelId: String = DEFAULT_MODEL_ID,
    private val temperature: Double? = null,
    private val maxOutputTokens: Int? = null,
    private val taskStore: TaskStore? = null,
    private val attachmentStore: AttachmentStore? = null,
    private val eventSink: AgentEventSink? = null,
    private val toolLedger: ToolExecutionLedger? = null,
    private val modelTimeoutMs: Long = DEFAULT_MODEL_TIMEOUT_MS,
    private val modelContextWindow: Int = DEFAULT_MODEL_WINDOW,
    private val toolFilter: (List<ToolSpec>) -> List<ToolSpec> = { it },
    private val maxWallTimeMs: Long = DEFAULT_MAX_WALL_TIME_MS,
    private val traceSink: RunTraceSink? = null,
    private val eventJournal: EventJournal? = null,
    private val maxInputTokensPerRun: Int = 0,
    private val maxOutputTokensPerRun: Int = 0,
    private val maxCostUsdPerRun: Double = 0.0,
) : AgentRuntime {

    private val runs = ConcurrentHashMap<String, RunState>()

    override fun run(request: RunRequest): RunHandle {
        val events = MutableSharedFlow<AgentEvent>(
            replay = 0,
            extraBufferCapacity = EVENT_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.SUSPEND,
        )
        val deferred = CompletableDeferred<RunResult>()
        val state = RunState(events = events)
        val recorder = RunRecorder(request)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var cancellation: CancellationException? = null
            val queue = sessionQueue as? DefaultSessionQueue
            val queueStartNanos = System.nanoTime()
            val trace = RunTraceRecorder(request)
            val outcome: RunResult = try {
                val ticket = sessionQueue.enqueue(request.session, request)
                val rejected = if (ticket.dropped) ticket.droppedReason ?: QUEUE_DROPPED_REASON else null
                if (rejected != null) {
                    RunResult.Cancelled(rejected)
                } else if (queue != null && !queue.claim(request.session, request.runId)) {
                    RunResult.Cancelled(queue.droppedReason(request.session, request.runId) ?: QUEUE_DROPPED_REASON)
                } else {
                    val handle = sessionManager.open(request.session)
                    handle.mutex.withLock {
                        trace.queue(elapsedMs(queueStartNanos))
                        drive(request, events, recorder, trace)
                    }
                }
            } catch (c: CancellationException) {
                cancellation = c
                RunResult.Cancelled(c.message ?: CANCELLED_REASON)
            } catch (error: Throwable) {
                RunResult.Failed(error)
            }
            withContext(NonCancellable) {
                recorder.finish(
                    when (outcome) {
                        is RunResult.Completed -> CoreRunState.COMPLETED
                        is RunResult.Failed -> CoreRunState.FAILED
                        is RunResult.Cancelled -> CoreRunState.CANCELLED
                        is RunResult.RequiresApproval -> CoreRunState.AWAITING_APPROVAL
                    }
                )
                trace.finish(outcome)
                transition(events, request, terminalStateOf(outcome))
                publish(events, request, AgentEvent.RunFinished(request.runId, outcome))
                deferred.complete(outcome)
                runs.remove(request.runId, state)
                queue?.release(request.session, request.runId)
            }
            cancellation?.let { throw it }
        }
        state.job = job
        runs[request.runId] = state
        eventSink?.onRunEvents(request.runId, events)
        job.invokeOnCompletion { cause ->
            if (!deferred.isCompleted) {
                val outcome = when {
                    cause == null -> RunResult.Cancelled(CANCELLED_REASON)
                    cause is CancellationException -> RunResult.Cancelled(cause.message ?: CANCELLED_REASON)
                    else -> RunResult.Failed(cause)
                }
                val finishedEvent = AgentEvent.RunFinished(request.runId, outcome)
                eventJournal?.record(sessionIdOf(request.session), request.runId, finishedEvent)
                events.tryEmit(finishedEvent)
                deferred.complete(outcome)
                runs.remove(request.runId, state)
            }
        }
        job.start()
        return DefaultRunHandle(request.runId, job, deferred)
    }

    override suspend fun cancel(runId: String): Boolean {
        val state = runs[runId] ?: return false
        state.job?.cancel()
        return true
    }

    override fun observe(runId: String): Flow<AgentEvent> =
        runs[runId]?.events ?: emptyFlow<AgentEvent>()

    private suspend fun drive(
        request: RunRequest,
        events: MutableSharedFlow<AgentEvent>,
        recorder: RunRecorder,
        trace: RunTraceRecorder,
    ): RunResult {
        val runId = request.runId
        val session = request.session
        val caller = request.input.sender
        val runStartNanos = System.nanoTime()
        publish(events, request, AgentEvent.RunStarted(runId, session))
        transition(events, request, TurnState.PLANNING)
        recorder.start()
        val store = attachmentStore
        val userMessageText = if (request.input.attachments.isNotEmpty() && store != null) {
            request.input.text + "\n\n[附件]\n" + store.describe(request.input.attachments)
        } else {
            request.input.text
        }
        var currentUserMessage = userMessageText
        var currentUserMessageId = request.input.messageId
        memoryAdapter.appendUserMessage(session, userMessageText, currentUserMessageId)
        val tools = toolFilter(toolRegistry.list())
        val exposedToolNames = tools.map { it.name }.toSet()
        val skills: List<Skill> = try {
            skillRegistry?.match(request.input.text) ?: emptyList()
        } catch (error: Throwable) {
            emptyList()
        }
        val maxTurns = if (request.maxTurns > 0) request.maxTurns else maxTurnsDefault
        var lastText = ""
        var turn = 0
        var emptyCorrections: Int = 0
        var invalidArgumentCorrections: Int = 0
        var duplicateCorrections: Int = 0
        var consecutiveToolFailures: Int = 0
        var lastMeasurement: TokenMeasurement? = null
        val executedCalls: MutableMap<String, String> = mutableMapOf<String, String>()
        var lastCallSignature: String? = null
        var signatureRepeats: Int = 0
        val warnedBudgets: MutableSet<String> = mutableSetOf()
        while (turn < maxTurns) {
            turn += 1
            val elapsed = elapsedMs(runStartNanos)
            if (maxWallTimeMs > 0 && elapsed > maxWallTimeMs) {
                return budgetStopResult(lastText, WALL_TIME_EXCEEDED_REASON, tokenMeter.snapshot(runId))
            }
            checkBudgetWarning(events, request, BUDGET_KIND_WALL_TIME, elapsed, maxWallTimeMs, warnedBudgets)
            val snapshot = tokenMeter.snapshot(runId)
            if (maxOutputTokensPerRun > 0 && snapshot.outputTokens > maxOutputTokensPerRun) {
                return budgetStopResult(lastText, OUTPUT_TOKEN_BUDGET_EXCEEDED_REASON, snapshot)
            }
            checkBudgetWarning(
                events,
                request,
                BUDGET_KIND_OUTPUT_TOKENS,
                snapshot.outputTokens.toLong(),
                maxOutputTokensPerRun.toLong(),
                warnedBudgets,
            )
            val estimatedCost = estimateRunCostUsd(snapshot.inputTokens, snapshot.outputTokens)
            if (maxCostUsdPerRun > 0.0 && estimatedCost > maxCostUsdPerRun) {
                return budgetStopResult(lastText, COST_BUDGET_EXCEEDED_REASON, snapshot)
            }
            checkBudgetWarning(
                events,
                request,
                BUDGET_KIND_COST,
                (estimatedCost * BUDGET_COST_SCALE).toLong(),
                (maxCostUsdPerRun * BUDGET_COST_SCALE).toLong(),
                warnedBudgets,
            )
            var systemPrompt = request.systemPrompt ?: systemPromptBuilder.build(
                PromptContext(
                    session = session,
                    caller = caller,
                    tools = tools,
                    skills = skills,
                    nowMillis = clock(),
                )
            )
            val memoryStartNanos = System.nanoTime()
            val contextOutcome = contextManager.build(
                ContextRequest(
                    session = session,
                    currentUserMessage = currentUserMessage,
                    systemPrompt = systemPrompt,
                    toolDefinitions = tools.map { it.name },
                    modelContextWindow = modelContextWindow,
                    currentUserMessageId = currentUserMessageId,
                )
            )
            trace.memory(elapsedMs(memoryStartNanos))
            trace.prompt(contextOutcome.result.renderedPrompt.length)
            if (!contextOutcome.accepted) {
                return RunResult.Failed(
                    IllegalStateException(
                        contextOutcome.rejectionReason ?: budgetRejection(contextOutcome.result)
                    )
                )
            }
            val injectedIds = contextOutcome.result.injectedMemoryIds
            if (injectedIds.isNotEmpty()) {
                publish(
                    events,
                    request,
                    AgentEvent.MemoryInjected(runId, injectedIds, contextOutcome.result.inputTokens),
                )
            }
            if (contextOutcome.rebuildSystemPrompt || contextManager.consumeRebuildRequired(session)) {
                systemPrompt = systemPromptBuilder.build(
                    PromptContext(
                        session = session,
                        caller = caller,
                        tools = tools,
                        skills = skills,
                        nowMillis = clock(),
                    )
                )
            }
            val messages = buildMessages(contextOutcome.result)
            if (contextOutcome.result.compactionTriggered) {
                val before = tokenMeter.snapshot(runId).totalTokens
                val after = tokenMeter.measure(messages, tools).totalTokens
                publish(events, request, AgentEvent.ContextCompacted(before, after))
            }
            if (contextOutcome.remeasureTokens) {
                lastMeasurement = tokenMeter.measure(messages, tools)
            }
            if (maxInputTokensPerRun > 0) {
                val measurement = lastMeasurement ?: tokenMeter.measure(messages, tools)
                if (measurement.inputTokens > maxInputTokensPerRun) {
                    return RunResult.Failed(IllegalStateException(INPUT_TOKEN_BUDGET_EXCEEDED_REASON))
                }
                checkBudgetWarning(
                    events,
                    request,
                    BUDGET_KIND_INPUT_TOKENS,
                    measurement.inputTokens.toLong(),
                    maxInputTokensPerRun.toLong(),
                    warnedBudgets,
                )
            }
            transition(events, request, TurnState.THINKING)
            val textBuffer = StringBuilder()
            val toolCalls = mutableListOf<ToolCall>()
            val modelRequest = ModelRequest(
                modelId = modelId,
                messages = messages,
                tools = tools,
                temperature = temperature,
                maxOutputTokens = maxOutputTokens,
                stream = true,
            )
            val modelStartNanos = System.nanoTime()
            val streamFailed = try {
                try {
                    collectModelStream(modelRequest, request, events, textBuffer, toolCalls, trace, modelStartNanos)
                    false
                } catch (timeout: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    true
                }
            } catch (cancelled: CancellationException) {
                trace.model(elapsedMs(modelStartNanos))
                persistPartialOutput(session, textBuffer)
                throw cancelled
            }
            trace.model(elapsedMs(modelStartNanos))
            if (streamFailed) {
                return RunResult.Failed(IllegalStateException(MODEL_TIMEOUT_REASON))
            }
            val text = textBuffer.toString()
            if (text.isBlank() && toolCalls.isEmpty()) {
                if (emptyCorrections >= MAX_CORRECTION_LIMIT) {
                    return RunResult.Failed(IllegalStateException(EMPTY_RESPONSE_EXHAUSTED_REASON))
                }
                emptyCorrections += 1
                val correctionId = idFactory()
                memoryAdapter.appendUserMessage(session, EMPTY_RESPONSE_CORRECTION, correctionId)
                currentUserMessage = EMPTY_RESPONSE_CORRECTION
                currentUserMessageId = correctionId
                continue
            }
            if (toolCalls.isEmpty()) {
                memoryAdapter.appendAssistantMessage(session, text, idFactory())
            } else {
                memoryAdapter.appendAssistantToolCalls(session, text, toolCalls, idFactory())
            }
            lastText = text
            if (toolCalls.isEmpty()) {
                recorder.turn(turn, text)
                publish(events, request, AgentEvent.MessageProduced(runId, text))
                launchMemoryExtraction(session)
                return RunResult.Completed(text, tokenMeasurement = lastMeasurement ?: tokenMeter.snapshot(runId))
            }
            recorder.pending(turn, text, toolCalls)
            if (toolCalls.isNotEmpty()) transition(events, request, TurnState.TOOL_CALLING)
            for (call in toolCalls) {
                val key = call.callId
                val previous = executedCalls[key]
                val signature = callSignature(call)
                if (signature == lastCallSignature) {
                    signatureRepeats += 1
                } else {
                    lastCallSignature = signature
                    signatureRepeats = 1
                }
                if (signatureRepeats >= MAX_IDENTICAL_CALL_REPEATS) {
                    return RunResult.Failed(
                        IllegalStateException("$LOOP_DETECTED_REASON: ${call.name} 连续重复 $signatureRepeats 次")
                    )
                }
                var executed = true
                val outcome: ToolOutcome = if (previous != null) {
                    executed = false
                    if (duplicateCorrections >= MAX_CORRECTION_LIMIT) {
                        return RunResult.Failed(IllegalStateException(DUPLICATE_CALL_EXHAUSTED_REASON))
                    }
                    duplicateCorrections += 1
                    ToolOutcome(
                        ToolResult.Failure(call.callId, "同一个 callId 已经执行过，结果是: $previous"),
                        DEFAULT_MAX_RESULT_CHARS,
                    )
                } else {
                    val argsHash = canonicalArgsHash(call.name, call.arguments)
                    val idemKey = idempotencyKey(runId, turn, call.name, argsHash)
                    val executor = toolRegistry.get(call.name)?.takeIf { call.name in exposedToolNames }
                    val validation = executor?.validate(call)
                    if (validation != null && !validation.isOk) {
                        executed = false
                        if (invalidArgumentCorrections >= MAX_CORRECTION_LIMIT) {
                            return RunResult.Failed(IllegalStateException(INVALID_ARGUMENT_EXHAUSTED_REASON))
                        }
                        invalidArgumentCorrections += 1
                        ToolOutcome(
                            ToolResult.Failure(
                                call.callId,
                                "参数错误: " + validation.errors.joinToString("; "),
                            ),
                            executor?.maxResultChars ?: DEFAULT_MAX_RESULT_CHARS,
                        )
                    } else {
                        val cached = cachedLedgerResult(runId, idemKey)
                        if (cached != null) {
                            ToolOutcome(
                                ToolResult.Success(call.callId, cached),
                                executor?.maxResultChars ?: DEFAULT_MAX_RESULT_CHARS,
                            )
                        } else {
                            recordLedger(runId, call, ToolLedgerState.EXECUTING, null, argsHash, idemKey)
                            val toolStartNanos = System.nanoTime()
                            val toolOutcome = runTool(call, request, events, recorder, exposedToolNames)
                            trace.tool(elapsedMs(toolStartNanos))
                            recordLedger(
                                runId,
                                call,
                                ledgerStateOf(toolOutcome.result),
                                toolOutcome.result.contentOrNull()?.take(LEDGER_SUMMARY_MAX_CHARS),
                                argsHash,
                                idemKey,
                            )
                            toolOutcome
                        }
                    }
                }
                publish(events, request, AgentEvent.ToolFinished(runId, outcome.result))
                val rendered = renderResult(outcome.result, outcome.maxChars)
                memoryAdapter.appendToolMessage(session, call.callId, rendered)
                if (executed) executedCalls[key] = rendered
                when (outcome.result) {
                    is ToolResult.Failure, is ToolResult.Denied -> consecutiveToolFailures += 1
                    else -> consecutiveToolFailures = 0
                }
                if (consecutiveToolFailures >= MAX_CONSECUTIVE_TOOL_FAILURES) {
                    return RunResult.Failed(IllegalStateException(TOOL_FAILURE_EXHAUSTED_REASON))
                }
            }
            recorder.batchDone(turn, text)
        }
        launchMemoryExtraction(session)
        return RunResult.Completed(
            lastText + MAX_TURNS_TRUNCATION_NOTICE,
            tokenMeasurement = lastMeasurement ?: tokenMeter.snapshot(runId),
        )
    }

    private fun launchMemoryExtraction(session: SessionKey) {
        scope.launch {
            runCatching { memoryAdapter.extractMemories(session) }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        }
    }

    private suspend fun persistPartialOutput(session: SessionKey, textBuffer: StringBuilder) {
        val partial = textBuffer.toString()
        if (partial.isBlank()) return
        withContext(NonCancellable) {
            runCatching { memoryAdapter.appendAssistantMessage(session, partial, idFactory()) }
        }
    }

    private fun callSignature(call: ToolCall): String =
        call.name + "\u0000" + canonicalArgs(call.arguments)

    private fun canonicalArgs(element: JsonElement): String = when (element) {
        is JsonObject -> element.keys.sorted().joinToString(prefix = "{", postfix = "}", separator = ",") { key ->
            JsonPrimitive(key).toString() + ":" + canonicalArgs(element.getValue(key))
        }
        is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalArgs(it) }
        is JsonNull -> "null"
        is JsonPrimitive -> element.toString()
    }

    private fun elapsedMs(startNanos: Long): Long =
        ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)

    private suspend fun checkBudgetWarning(
        events: MutableSharedFlow<AgentEvent>,
        request: RunRequest,
        kind: String,
        used: Long,
        limit: Long,
        warned: MutableSet<String>,
    ) {
        if (limit <= 0L) return
        if (used * BUDGET_WARNING_DENOMINATOR < limit * BUDGET_WARNING_NUMERATOR) return
        if (!warned.add(kind)) return
        publish(events, request, AgentEvent.BudgetWarning(request.runId, kind, used, limit))
    }

    private fun budgetStopResult(lastText: String, reason: String, snapshot: TokenMeasurement): RunResult =
        if (lastText.isBlank()) {
            RunResult.Failed(IllegalStateException(reason))
        } else {
            RunResult.Completed(
                lastText + BUDGET_PARTIAL_OUTPUT_NOTICE + reason + "]",
                tokenMeasurement = snapshot,
            )
        }

    private fun estimateRunCostUsd(inputTokens: Int, outputTokens: Int): Double =
        inputTokens.toDouble() / 1_000_000.0 * TRACE_INPUT_USD_PER_MILLION +
            outputTokens.toDouble() / 1_000_000.0 * TRACE_OUTPUT_USD_PER_MILLION

    private suspend fun collectModelStream(
        modelRequest: ModelRequest,
        request: RunRequest,
        events: MutableSharedFlow<AgentEvent>,
        textBuffer: StringBuilder,
        toolCalls: MutableList<ToolCall>,
        trace: RunTraceRecorder,
        modelStartNanos: Long,
    ) {
        val runId = request.runId
        val budget = modelTimeoutMs.takeIf { it > 0 } ?: DEFAULT_MODEL_TIMEOUT_MS
        var streaming = false
        withTimeout(budget) {
            modelGateway.complete(modelRequest).collect { event ->
                when (event) {
                    is ModelStreamEvent.TextDelta -> {
                        if (!streaming) {
                            streaming = true
                            transition(events, request, TurnState.STREAMING)
                            trace.firstToken(elapsedMs(modelStartNanos))
                        }
                        textBuffer.append(event.text)
                        publish(events, request, AgentEvent.ModelDelta(runId, event.text))
                    }
                    is ModelStreamEvent.ToolCallComplete -> toolCalls.add(event.call)
                    is ModelStreamEvent.Usage ->
                        tokenMeter.recordUsage(runId, Usage(event.inputTokens, event.outputTokens))
                    is ModelStreamEvent.ToolCallDelta -> Unit
                    ModelStreamEvent.Done -> Unit
                }
            }
        }
    }

    private suspend fun runTool(
        call: ToolCall,
        request: RunRequest,
        events: MutableSharedFlow<AgentEvent>,
        recorder: RunRecorder,
        exposedToolNames: Set<String>,
    ): ToolOutcome {
        val runId = request.runId
        val session = request.session
        val caller = request.input.sender
        publish(events, request, AgentEvent.ToolRequested(runId, call))
        val executor = toolRegistry.get(call.name)?.takeIf { call.name in exposedToolNames }
            ?: return ToolOutcome(
                ToolResult.Failure(call.callId, "unknown tool: ${call.name}"),
                DEFAULT_MAX_RESULT_CHARS,
            )
        val spec = executor.spec
        val denial: String? = when (val decision = policyEngine.check(PolicyRequest(spec, call, caller, session))) {
            PolicyDecision.Allow -> null
            PolicyDecision.Deny -> "policy denied"
            is PolicyDecision.Ask -> askApproval(decision.prompt, spec.name, request, events, recorder)
        }
        if (denial != null) {
            return ToolOutcome(ToolResult.Denied(call.callId, denial), executor.maxResultChars)
        }
        val result = executeTool(executor, call, session, runId, caller)
        return ToolOutcome(result, executor.maxResultChars)
    }

    private suspend fun recordLedger(
        runId: String,
        call: ToolCall,
        state: ToolLedgerState,
        summary: String?,
        argsHash: String,
        idemKey: String,
    ) {
        val ledger = toolLedger ?: return
        val entry = ToolLedgerEntry(
            runId = runId,
            callId = call.callId,
            toolName = call.name,
            state = state,
            updatedAt = clock(),
            resultSummary = summary,
            argsHash = argsHash,
            idempotencyKey = idemKey,
        )
        runCatching { ledger.record(entry) }.onFailure { error ->
            if (error is CancellationException) throw error
        }
    }

    private suspend fun cachedLedgerResult(runId: String, idemKey: String): String? {
        val ledger = toolLedger ?: return null
        return runCatching {
            ledger.findByRun(runId).firstOrNull {
                it.idempotencyKey == idemKey && it.state == ToolLedgerState.SUCCEEDED && it.resultSummary != null
            }?.resultSummary
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }.getOrNull()
    }

    private fun ledgerStateOf(result: ToolResult): ToolLedgerState = when (result) {
        is ToolResult.Success -> ToolLedgerState.SUCCEEDED
        is ToolResult.Denied -> ToolLedgerState.DENIED
        is ToolResult.Failure -> ToolLedgerState.FAILED
        is ToolResult.Progress -> ToolLedgerState.EXECUTING
    }

    private suspend fun askApproval(
        prompt: String,
        toolName: String,
        request: RunRequest,
        events: MutableSharedFlow<AgentEvent>,
        recorder: RunRecorder,
    ): String? {
        val approval = ApprovalRequest(idFactory(), request.session, prompt, toolName, request.runId)
        recorder.state(CoreRunState.AWAITING_APPROVAL)
        transition(events, request, TurnState.AWAITING_APPROVAL)
        publish(events, request, AgentEvent.ApprovalAsked(approval.id, toolName))
        return try {
            val outcome = approvalService.requestApproval(approval, approvalTimeoutMs)
            publish(events, request, AgentEvent.ApprovalDecided(approval.id, toolName, outcome))
            if (outcome.isApproved) null else outcome.rejectReason()
        } finally {
            withContext(NonCancellable) {
                recorder.state(CoreRunState.RUNNING)
                transition(events, request, TurnState.TOOL_CALLING)
            }
        }
    }

    private suspend fun publish(
        events: MutableSharedFlow<AgentEvent>,
        request: RunRequest,
        event: AgentEvent,
    ) {
        eventJournal?.record(sessionIdOf(request.session), request.runId, event)
        events.emit(event)
    }

    private suspend fun transition(
        events: MutableSharedFlow<AgentEvent>,
        request: RunRequest,
        state: TurnState,
    ) {
        publish(events, request, AgentEvent.StateChanged(request.runId, state))
    }

    private fun terminalStateOf(outcome: RunResult): TurnState = when (outcome) {
        is RunResult.Completed -> TurnState.COMPLETED
        is RunResult.Failed -> TurnState.FAILED
        is RunResult.Cancelled -> TurnState.CANCELLED
        is RunResult.RequiresApproval -> TurnState.AWAITING_APPROVAL
    }

    fun replayEvents(sessionId: String, afterSeq: Long): List<HarnessEventEnvelope> =
        eventJournal?.replay(sessionId, afterSeq).orEmpty()

    fun lastEventSeq(sessionId: String): Long = eventJournal?.lastSeq(sessionId) ?: 0L

    private suspend fun executeTool(
        executor: ToolExecutor,
        call: ToolCall,
        session: SessionKey,
        runId: String,
        caller: UserIdentity,
    ): ToolResult {
        val ctx = ToolContext(session = session, runId = runId, caller = caller)
        val budget = executor.spec.timeoutMs.takeIf { it > 0 } ?: toolTimeoutMs
        return try {
            val terminal = withTimeout(budget) {
                executor.execute(call, ctx).filter { it.isTerminal() }.firstOrNull()
            }
            terminal ?: ToolResult.Failure(call.callId, "tool produced no result")
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            ToolResult.Failure(call.callId, "tool timeout")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ToolResult.Failure(call.callId, error.message ?: error.javaClass.simpleName)
        }
    }

    private suspend fun renderResult(result: ToolResult, maxChars: Int): String {
        val limit = if (maxChars > 0) maxChars else DEFAULT_MAX_RESULT_CHARS
        val content = result.contentOrNull() ?: ""
        if (content.length < SPILL_THRESHOLD_CHARS) return resultPruner.prune(content, limit)
        val path = try {
            spillStore.spill(result.callId, content)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            null
        }
        if (path.isNullOrBlank()) return resultPruner.prune(content, limit)
        val preview = resultPruner.prune(content, minOf(limit, SPILL_PREVIEW_CHARS))
        return "$preview\n[工具结果已落盘: $path] 完整内容在 $path，可用 read_file 工具读"
    }

    private fun buildMessages(context: ContextResult): List<ChatMessage> {
        val messages = mutableListOf<ChatMessage>()
        val contextText = if (context.renderedPrompt.isNotBlank()) context.renderedPrompt
        else context.blocks.joinToString("\n\n") { it.text }
        if (contextText.isNotBlank()) messages += ChatMessage.user(contextText)
        return messages
    }

    private fun budgetRejection(context: ContextResult): String {
        val percent = (context.contextUsage * 100).toInt()
        return "上下文预算不足，本次请求被拒绝（当前用量约 $percent%）"
    }

    private class RunState(
        val events: MutableSharedFlow<AgentEvent>,
    ) {
        @Volatile
        var job: Job? = null
    }

    private inner class RunRecorder(private val request: RunRequest) {

        private var record: RunRecord? = null
        private var baseTurns: Int = 0

        suspend fun start() {
            val store = taskStore ?: return
            val now = clock()
            val created = RunRecord(
                runId = request.runId,
                session = request.session,
                state = CoreRunState.RUNNING,
                turns = 0,
                lastMessage = null,
                pendingToolCalls = emptyList(),
                createdAt = now,
                updatedAt = now,
            )
            if (runCatching { store.create(created) }.isSuccess) {
                record = created
                return
            }
            val existing = runCatching { store.get(request.runId) }.getOrNull()
            record = existing
            baseTurns = existing?.turns ?: 0
        }

        suspend fun turn(turns: Int, lastMessage: String?) {
            persist { it.copy(turns = baseTurns + turns, lastMessage = lastMessage) }
        }

        suspend fun pending(turns: Int, lastMessage: String?, calls: List<ToolCall>) {
            persist {
                it.copy(
                    turns = baseTurns + turns,
                    lastMessage = lastMessage,
                    pendingToolCalls = calls,
                )
            }
        }

        suspend fun batchDone(turns: Int, lastMessage: String?) {
            persist {
                it.copy(
                    turns = baseTurns + turns,
                    lastMessage = lastMessage,
                    pendingToolCalls = emptyList(),
                )
            }
        }

        suspend fun state(state: CoreRunState) {
            persist { it.copy(state = state) }
        }

        suspend fun finish(state: CoreRunState) {
            persist { it.copy(state = state) }
        }

        private suspend fun persist(transform: (RunRecord) -> RunRecord) {
            val store = taskStore ?: return
            val existing = record ?: return
            val next = transform(existing).copy(updatedAt = clock())
            record = next
            runCatching { store.update(next) }
        }
    }

    private data class ToolOutcome(val result: ToolResult, val maxChars: Int)

    private inner class RunTraceRecorder(private val request: RunRequest) {

        private val startNanos: Long = System.nanoTime()
        private var queueMs: Long = 0L
        private var memoryRetrievalMs: Long = 0L
        private var modelMs: Long = 0L
        private var toolMs: Long = 0L
        private var ttftMs: Long = 0L
        private var promptChars: Int = 0

        fun queue(ms: Long) {
            queueMs += ms
        }

        fun memory(ms: Long) {
            memoryRetrievalMs += ms
        }

        fun model(ms: Long) {
            modelMs += ms
        }

        fun tool(ms: Long) {
            toolMs += ms
        }

        fun firstToken(ms: Long) {
            if (ttftMs > 0L) return
            ttftMs = ms
        }

        fun prompt(chars: Int) {
            promptChars = chars
        }

        fun finish(outcome: RunResult) {
            val sink = traceSink ?: return
            runCatching {
                val measurement = tokenMeter.snapshot(request.runId)
                val inputTokens = measurement.inputTokens
                val outputTokens = measurement.outputTokens
                val entry = RunTraceEntry(
                    runId = request.runId,
                    sessionId = request.session.chatId,
                    modelId = modelId,
                    queueMs = queueMs,
                    memoryRetrievalMs = memoryRetrievalMs,
                    modelMs = modelMs,
                    toolMs = toolMs,
                    totalMs = elapsedMs(startNanos),
                    inputTokens = inputTokens,
                    outputTokens = outputTokens,
                    estimatedCostUsd = estimateCostUsd(inputTokens, outputTokens),
                    finalStatus = when (outcome) {
                        is RunResult.Completed -> TRACE_STATUS_COMPLETED
                        is RunResult.Cancelled -> TRACE_STATUS_CANCELLED
                        is RunResult.Failed -> TRACE_STATUS_FAILED
                        is RunResult.RequiresApproval -> TRACE_STATUS_REQUIRES_APPROVAL
                    },
                    ttftMs = ttftMs,
                    promptChars = promptChars,
                )
                sink.record(entry)
            }
        }

        private fun estimateCostUsd(inputTokens: Int, outputTokens: Int): Double =
            inputTokens.toDouble() / 1_000_000.0 * TRACE_INPUT_USD_PER_MILLION +
                outputTokens.toDouble() / 1_000_000.0 * TRACE_OUTPUT_USD_PER_MILLION
    }

    private class DefaultRunHandle(
        override val runId: String,
        override val job: Job,
        private val result: CompletableDeferred<RunResult>,
    ) : RunHandle {
        override suspend fun await(): RunResult = result.await()
    }

    companion object {
        fun sessionIdOf(session: SessionKey): String =
            session.platform + ":" + session.botAccountId + ":" + session.chatType.name + ":" + session.chatId

        const val DEFAULT_MODEL_ID: String = "default"
        const val DEFAULT_MAX_TURNS: Int = 32
        const val DEFAULT_TOOL_TIMEOUT_MS: Long = 30_000
        const val DEFAULT_APPROVAL_TIMEOUT_MS: Long = 60_000
        const val DEFAULT_MODEL_TIMEOUT_MS: Long = 120_000
        const val DEFAULT_MODEL_WINDOW: Int = 128000
        const val MODEL_TIMEOUT_REASON: String = "模型请求超时"
        const val EVENT_BUFFER_CAPACITY: Int = 64
        const val CANCELLED_REASON: String = "run cancelled"
        const val QUEUE_DROPPED_REASON: String = "同会话排队已满，本次请求被丢弃"
        const val MAX_CORRECTION_LIMIT: Int = 2
        const val EMPTY_RESPONSE_CORRECTION: String = "你刚才没有给出任何内容，请重试或用工具。"
        const val EMPTY_RESPONSE_EXHAUSTED_REASON: String = "模型连续空响应次数超过上限"
        const val INVALID_ARGUMENT_EXHAUSTED_REASON: String = "工具参数错误次数超过上限"
        const val DUPLICATE_CALL_EXHAUSTED_REASON: String = "同一 run 内重复调用次数超过上限"
        const val MAX_CONSECUTIVE_TOOL_FAILURES: Int = 3
        const val TOOL_FAILURE_EXHAUSTED_REASON: String = "工具连续失败次数超过上限"
        const val MAX_TURNS_TRUNCATION_NOTICE: String = "\n[已达最大轮数上限，本次运行被提前结束]"
        const val LEDGER_SUMMARY_MAX_CHARS: Int = 512
        const val SPILL_THRESHOLD_CHARS: Int = 8_192
        const val SPILL_PREVIEW_CHARS: Int = 2_048
        const val MAX_IDENTICAL_CALL_REPEATS: Int = 3
        const val LOOP_DETECTED_REASON: String = "loop detected"
        const val INPUT_TOKEN_BUDGET_EXCEEDED_REASON: String = "input token budget exceeded"
        const val OUTPUT_TOKEN_BUDGET_EXCEEDED_REASON: String = "output token budget exceeded"
        const val COST_BUDGET_EXCEEDED_REASON: String = "cost budget exceeded"
        const val DEFAULT_MAX_WALL_TIME_MS: Long = 600_000L
        const val WALL_TIME_EXCEEDED_REASON: String = "wall time budget exceeded"
        const val TRACE_STATUS_COMPLETED: String = "completed"
        const val TRACE_STATUS_CANCELLED: String = "cancelled"
        const val TRACE_STATUS_FAILED: String = "failed"
        const val TRACE_STATUS_REQUIRES_APPROVAL: String = "requires_approval"
        const val TRACE_INPUT_USD_PER_MILLION: Double = 0.0
        const val TRACE_OUTPUT_USD_PER_MILLION: Double = 0.0
        const val BUDGET_KIND_INPUT_TOKENS: String = "input_tokens"
        const val BUDGET_KIND_OUTPUT_TOKENS: String = "output_tokens"
        const val BUDGET_KIND_COST: String = "cost"
        const val BUDGET_KIND_WALL_TIME: String = "wall_time"
        const val BUDGET_WARNING_NUMERATOR: Long = 4
        const val BUDGET_WARNING_DENOMINATOR: Long = 5
        const val BUDGET_COST_SCALE: Double = 1_000_000.0
        const val BUDGET_PARTIAL_OUTPUT_NOTICE: String = "\n\n[预算耗尽，已停止，以上为部分输出："
    }
}
