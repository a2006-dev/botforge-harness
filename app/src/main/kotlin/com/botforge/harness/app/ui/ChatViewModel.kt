package com.botforge.harness.app.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.withFrameNanos
import com.botforge.harness.app.ApprovalActivity
import com.botforge.harness.app.HarnessApplication
import com.botforge.harness.app.HarnessHolder
import com.botforge.harness.app.HarnessService
import com.botforge.harness.app.ModelSettings
import com.botforge.harness.app.PluginMarketActivity
import com.botforge.harness.core.AgentEvent
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.core.Attachment
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.EVENT_SCHEMA_VERSION
import com.botforge.harness.core.HarnessEventEnvelope
import com.botforge.harness.core.HarnessJson
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.PlatformRole
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.RiskTier
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.ToolCall
import com.botforge.harness.core.ToolEffect
import com.botforge.harness.core.ToolResult
import com.botforge.harness.core.UserIdentity
import com.botforge.harness.core.toAgentEvent
import com.botforge.harness.memory.SessionScopeIds
import com.botforge.harness.runtime.DefaultAgentRuntime
import com.botforge.memory.MemoryCategory
import com.botforge.memory.MemoryStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ChatDisplayRow(
    val message: UiMessage,
    val isFirstInGroup: Boolean,
    val isLastInGroup: Boolean,
    val showDateHeader: Boolean,
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    val store = ChatStore()

    private val app: Application = application

    private val holder: HarnessHolder?
        get() = (app as? HarnessApplication)?.harness

    private val buffers = ConcurrentHashMap<String, StringBuilder>()

    private val toolStartedAt = ConcurrentHashMap<String, Long>()

    private val eventStreamCursors = ConcurrentHashMap<String, Long>()

    private val configuredModelName = MutableStateFlow<String?>(null)

    val configuredModel: StateFlow<String?> = configuredModelName.asStateFlow()

    fun connectionStatus(sessionId: String): ConnectionStatus {
        val model = store.configuredModel.value
        if (model.isNullOrBlank()) return ConnectionStatus.OfflineUnconfigured
        val approval = store.approvals.firstOrNull { it.sessionId == sessionId }
        if (approval != null) return ConnectionStatus.AwaitingApproval
        val run = store.activeRuns(sessionId).firstOrNull()
        val streaming = store.messagesById.values.any { it.streaming && it.sessionId == sessionId }
        if (run != null) {
            val tool = run.activeToolName
            if (tool != null) return ConnectionStatus.RunningTool(tool, "")
            return ConnectionStatus.Thinking
        }
        if (streaming) return ConnectionStatus.Thinking
        return ConnectionStatus.Ready(model)
    }

    private val permissionListener = object : Shizuku.OnRequestPermissionResultListener {
        override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
            if (requestCode != SHIZUKU_REQUEST_CODE) return
            store.shizukuStatus.value =
                if (grantResult == PackageManager.PERMISSION_GRANTED) SHIZUKU_GRANTED else SHIZUKU_DENIED
        }
    }

    init {
        runCatching { Shizuku.addRequestPermissionResultListener(permissionListener) }
        store.themeMode.value = ThemeMode.DARK
        store.shizukuStatus.value = ""
        holder?.refreshConfiguredModel()
        holder?.configuredModelName?.let { flow ->
            viewModelScope.launch(Dispatchers.Main) {
                flow.collect { value ->
                    configuredModelName.value = value
                    store.configuredModel.value = value
                }
            }
        }
        bootstrapSession()
        viewModelScope.launch(Dispatchers.Main) {
            while (isActive) {
                withFrameNanos { }
                flushStreaming()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(APPROVAL_POLL_INTERVAL_MS)
                pollApprovals()
            }
        }
    }

    private fun bootstrapSession() {
        val session = defaultSession()
        val id = SessionScopeIds.of(session)
        store.sessionsById[id] = UiSession(
            id = id,
            session = session,
            title = "Local Agent",
            preview = "",
            lastTimestamp = System.currentTimeMillis(),
            kind = SessionKind.AGENT,
        )
        if (!store.sessionOrder.contains(id)) store.sessionOrder.add(id)
        store.activeSessionId.value = id
        viewModelScope.launch(Dispatchers.IO) { loadHistory(session, id) }
    }

    private fun defaultSession(): SessionKey = SessionKey(
        platform = SESSION_PLATFORM,
        botAccountId = SESSION_BOT_ACCOUNT_ID,
        chatType = ChatType.PRIVATE,
        chatId = SESSION_CHAT_ID,
    )

    fun createThread() {
        val session = defaultSession().copy(chatId = "local-chat-${UUID.randomUUID().toString().take(8)}")
        val id = SessionScopeIds.of(session)
        store.sessionsById[id] = UiSession(
            id = id,
            session = session,
            title = "Thread ${store.sessionsById.size + 1}",
            lastTimestamp = System.currentTimeMillis(),
            kind = SessionKind.AGENT,
        )
        store.sessionOrder.add(0, id)
        selectSession(id)
    }

    fun cycleThread(delta: Int) {
        val order = store.sessionOrder.filter { id -> store.sessionsById[id]?.archived == false }
        if (order.isEmpty()) return
        val current = order.indexOf(store.activeSessionId.value)
        val next = ((current + delta) % order.size + order.size) % order.size
        selectSession(order[next])
    }

    fun selectSession(id: String) {
        store.activeSessionId.value = id
        store.clearUnread(id)
        store.focusedToolCallId.value = null
        val session = store.sessionsById[id]?.session ?: return
        val empty = store.messageIds(id).isEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            if (empty) loadHistory(session, id)
            refreshMemoriesFor(session)
        }
    }

    private suspend fun loadHistory(session: SessionKey, sessionId: String) {
        val dao = holder?.memoryDao ?: return
        val records = runCatching { dao.messages(sessionId, 0L, HISTORY_LIMIT) }.getOrNull() ?: return
        onMain {
            records.forEach { record ->
                val role = when (record.role.name) {
                    "USER" -> UiRole.USER
                    "ASSISTANT" -> UiRole.ASSISTANT
                    else -> null
                } ?: return@forEach
                if (record.type.name != "TEXT") return@forEach
                if (record.content.isBlank()) return@forEach
                if (store.messagesById.containsKey(record.messageId)) return@forEach
                store.appendMessage(
                    UiMessage(
                        id = record.messageId,
                        sessionId = sessionId,
                        role = role,
                        text = record.content,
                        timestamp = record.createdAt,
                    )
                )
            }
        }
    }

    fun send() {
        val text = store.composerText.value.trim()
        if (text.isEmpty()) return
        val sessionId = store.activeSessionId.value
        val session = store.sessionsById[sessionId]?.session ?: return
        store.composerText.value = ""
        val activeHolder = holder
        if (activeHolder == null) {
            store.snackbarMessage.value = "Harness 尚未初始化"
            return
        }
        val userMessageId = UUID.randomUUID().toString()
        store.appendMessage(
            UiMessage(
                id = userMessageId,
                sessionId = sessionId,
                role = UiRole.USER,
                text = text,
                timestamp = System.currentTimeMillis(),
            )
        )
        val assistantMessageId = UUID.randomUUID().toString()
        store.appendMessage(
            UiMessage(
                id = assistantMessageId,
                sessionId = sessionId,
                role = UiRole.ASSISTANT,
                text = "",
                timestamp = System.currentTimeMillis(),
                streaming = true,
            )
        )
        val pendingAttachments: List<UiAttachment> = store.attachments.toList()
        store.attachments.clear()
        val runId = UUID.randomUUID().toString()
        store.runsById[runId] = UiRun(
            runId = runId,
            sessionId = sessionId,
            messageId = assistantMessageId,
            phase = RunPhase.RUNNING,
            startedAt = System.currentTimeMillis(),
        )
        store.updateMessage(assistantMessageId) { it.copy(runId = runId) }
        launchRun(activeHolder, session, sessionId, text, userMessageId, assistantMessageId, runId, pendingAttachments)
    }

    private fun launchRun(
        holder: HarnessHolder,
        session: SessionKey,
        sessionId: String,
        text: String,
        userMessageId: String,
        assistantMessageId: String,
        runId: String,
        attachments: List<UiAttachment>,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val request = RunRequest(
                session = session,
                input = InboundMessage(
                    session = session,
                    messageId = userMessageId,
                    text = text,
                    sender = UserIdentity(
                        userId = SESSION_USER_ID,
                        displayName = SESSION_USER_NAME,
                        roles = setOf(PlatformRole.OWNER),
                        isOwner = true,
                    ),
                    attachments = attachments.map { ui ->
                        Attachment(
                            id = ui.id,
                            kind = attachmentKind(ui.mimeType),
                            uri = ui.uri,
                            mimeType = ui.mimeType,
                            sizeBytes = ui.sizeBytes,
                        )
                    },
                ),
                runId = runId,
            )
            val handle = try {
                holder.runtime.run(request)
            } catch (error: Throwable) {
                onRunResult(runId, assistantMessageId, sessionId, session, text, RunResult.Failed(error))
                return@launch
            }
            val observeJob: Job = launch(Dispatchers.Default) {
                val streamed: Boolean = try {
                    consumeEventStream(
                        session = session,
                        streamSessionId = DefaultAgentRuntime.sessionIdOf(session),
                        runId = handle.runId,
                        messageId = assistantMessageId,
                        sessionId = sessionId,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    false
                }
                if (!streamed) {
                    runCatching {
                        holder.runtime.observe(handle.runId).collect { event ->
                            onEvent(handle.runId, assistantMessageId, sessionId, event)
                        }
                    }
                }
            }
            val result: RunResult? = try {
                handle.await()
            } catch (cancelled: CancellationException) {
                RunResult.Cancelled(cancelled.message ?: CANCELLED_REASON)
            } catch (error: Throwable) {
                RunResult.Failed(error)
            }
            withTimeoutOrNull(OBSERVE_DRAIN_MS) { observeJob.join() }
            observeJob.cancel()
            if (result != null) onRunResult(runId, assistantMessageId, sessionId, session, text, result)
        }
    }

    private fun attachmentKind(mimeType: String?): String {
        val type = mimeType?.trim().orEmpty()
        return when {
            type.startsWith("image/") -> "image"
            type.startsWith("audio/") -> "audio"
            type.startsWith("video/") -> "video"
            else -> "file"
        }
    }

    private suspend fun consumeEventStream(
        session: SessionKey,
        streamSessionId: String,
        runId: String,
        messageId: String,
        sessionId: String,
    ): Boolean {
        val activeHolder = holder ?: return false
        var cursor = eventStreamCursors[streamSessionId] ?: 0L
        val endpoint = activeHolder.eventStreamEndpointForRun(streamSessionId, cursor, runId) ?: return false
        val socket = Socket()
        try {
            val uri = URI(endpoint)
            val host = uri.host ?: return false
            val port = if (uri.port > 0) uri.port else DEFAULT_HTTP_PORT
            socket.soTimeout = EVENT_STREAM_READ_TIMEOUT_MS
            socket.connect(InetSocketAddress(host, port), EVENT_STREAM_CONNECT_TIMEOUT_MS)
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
            val query = uri.rawQuery
            val target = if (query.isNullOrEmpty()) path else "$path?$query"
            writer.write("GET $target HTTP/1.1\r\n")
            writer.write("Host: $host:$port\r\n")
            writer.write("Accept: text/event-stream\r\n")
            if (cursor > 0L) writer.write("Last-Event-ID: $cursor\r\n")
            writer.write("Connection: keep-alive\r\n")
            writer.write("\r\n")
            writer.flush()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val statusLine = reader.readLine() ?: return false
            if (!statusLine.contains(" 200")) return false
            while (true) {
                val header = reader.readLine() ?: return false
                if (header.isEmpty()) break
            }
            val data = StringBuilder()
            var frameId: Long? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val line = reader.readLine() ?: return false
                if (line.isNotEmpty()) {
                    when {
                        line.startsWith(SSE_ID_PREFIX) -> {
                            frameId = line.removePrefix(SSE_ID_PREFIX).trim().toLongOrNull()
                        }
                        line.startsWith(SSE_DATA_PREFIX) -> {
                            if (data.isNotEmpty()) data.append('\n')
                            data.append(line.removePrefix(SSE_DATA_PREFIX).removePrefix(" "))
                        }
                    }
                    continue
                }
                val raw = data.toString()
                data.setLength(0)
                val fallbackSeq = frameId
                frameId = null
                if (raw.isBlank()) continue
                val envelope = runCatching { decodeEventEnvelope(raw, fallbackSeq) }.getOrNull() ?: continue
                if (envelope.seq > cursor) cursor = envelope.seq
                eventStreamCursors[streamSessionId] = cursor
                if (envelope.runId != runId) continue
                val event = runCatching { envelope.toAgentEvent() }.getOrNull() ?: continue
                onEvent(runId, messageId, sessionId, event)
                if (event is AgentEvent.RunFinished) return true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return false
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun decodeEventEnvelope(raw: String, fallbackSeq: Long?): HarnessEventEnvelope? {
        val body = HarnessJson.parseToJsonElement(raw) as? JsonObject ?: return null
        val seq = body["seq"]?.jsonPrimitive?.longOrNull ?: fallbackSeq ?: return null
        val runId = body["runId"]?.jsonPrimitive?.contentOrNull ?: return null
        val sessionId = body["sessionId"]?.jsonPrimitive?.contentOrNull ?: return null
        val type = body["type"]?.jsonPrimitive?.contentOrNull ?: return null
        return HarnessEventEnvelope(
            schemaVersion = body["schemaVersion"]?.jsonPrimitive?.intOrNull ?: EVENT_SCHEMA_VERSION,
            runId = runId,
            sessionId = sessionId,
            seq = seq,
            ts = body["ts"]?.jsonPrimitive?.longOrNull ?: 0L,
            type = type,
            payload = body["payload"] ?: JsonNull,
        )
    }

    private suspend fun onEvent(runId: String, messageId: String, sessionId: String, event: AgentEvent) {
        when (event) {
            is AgentEvent.RunStarted -> registerSession(event.session)
            is AgentEvent.ModelDelta -> appendDelta(messageId, event.text)
            is AgentEvent.ToolRequested -> onToolRequested(runId, messageId, event.call)
            is AgentEvent.ToolFinished -> onToolFinished(event.result)
            is AgentEvent.MessageProduced -> finalizeMessage(messageId, event.text)
            is AgentEvent.RunFinished -> Unit
            is AgentEvent.ContextCompacted -> onMain {
                store.snackbarMessage.value =
                    "Context compacted ${event.before} → ${event.after} tokens"
            }
            is AgentEvent.ApprovalAsked -> onApprovalAsked(runId, sessionId, event.approvalId, event.toolName)
            is AgentEvent.ApprovalDecided -> onMain { store.removeApproval(event.approvalId) }
            is AgentEvent.MemoryInjected -> if (event.memoryIds.isNotEmpty()) onMain {
                store.updateMessage(messageId) { it.copy(memoryInjectedIds = event.memoryIds) }
            }
            is AgentEvent.StateChanged -> Unit
            is AgentEvent.BudgetWarning -> onMain {
                store.budgetWarning.value =
                    "${event.kind} budget ${event.used}/${event.limit} (${BUDGET_WARNING_PERCENT}% used)"
            }
        }
    }

    private suspend fun registerSession(session: SessionKey) {
        val id = SessionScopeIds.of(session)
        onMain {
            if (store.sessionsById.containsKey(id)) return@onMain
            val isTask = session.chatId.contains("#subagent/")
            store.sessionsById[id] = UiSession(
                id = id,
                session = session,
                title = session.chatId,
                lastTimestamp = System.currentTimeMillis(),
                kind = if (isTask) SessionKind.TASK else SessionKind.AGENT,
            )
            store.sessionOrder.add(id)
        }
    }

    private fun appendDelta(messageId: String, text: String) {
        val buffer = buffers.computeIfAbsent(messageId) { StringBuilder() }
        synchronized(buffer) { buffer.append(text) }
    }

    private suspend fun flushStreaming() {
        if (buffers.isEmpty()) return
        val snapshot = buffers.mapValues { (_, buffer) -> synchronized(buffer) { buffer.toString() } }
        snapshot.forEach { (messageId, text) ->
            if (store.streamingText[messageId] != text) store.streamingText[messageId] = text
        }
    }

    private suspend fun finalizeMessage(messageId: String, text: String) {
        val buffered = buffers.remove(messageId)?.let { buffer -> synchronized(buffer) { buffer.toString() } }
        val finalText = buffered?.takeIf { it.isNotBlank() } ?: text
        onMain {
            store.streamingText.remove(messageId)
            store.updateMessage(messageId) { it.copy(text = finalText, streaming = false) }
        }
    }

    private suspend fun onToolRequested(runId: String, messageId: String, call: ToolCall) {
        val spec = runCatching { holder?.toolRegistry?.get(call.name)?.spec }.getOrNull()
        val readOnly = spec == null ||
            spec.effect == ToolEffect.READ ||
            spec.riskTier == RiskTier.READ_ONLY
        val started = System.currentTimeMillis()
        toolStartedAt[call.callId] = started
        val input = call.arguments.toString()
        onMain {
            store.toolCallsById[call.callId] = UiToolCall(
                callId = call.callId,
                name = call.name,
                inputSummary = input,
                output = "",
                status = ToolStatus.RUNNING,
                startedAt = started,
                durationMs = null,
                readOnly = readOnly,
            )
            store.appendToolCall(messageId, call.callId)
            val run = store.runsById[runId] ?: return@onMain
            val total = store.messagesById[messageId]?.toolCalls?.size ?: 1
            store.runsById[runId] = run.copy(
                activeToolName = call.name,
                toolIndex = run.toolIndex + 1,
                toolTotal = maxOf(total, run.toolIndex + 1),
            )
        }
    }

    private suspend fun onToolFinished(result: ToolResult) {
        val callId = result.callId
        val started = toolStartedAt.remove(callId) ?: System.currentTimeMillis()
        val duration = (System.currentTimeMillis() - started).coerceAtLeast(0L)
        onMain {
            when (result) {
                is ToolResult.Progress -> store.updateToolCall(callId) { it.copy(output = result.note) }
                is ToolResult.Success -> store.updateToolCall(callId) {
                    it.copy(output = result.content, status = ToolStatus.SUCCESS, durationMs = duration)
                }
                is ToolResult.Failure -> store.updateToolCall(callId) {
                    it.copy(output = result.error, status = ToolStatus.FAILURE, durationMs = duration)
                }
                is ToolResult.Denied -> store.updateToolCall(callId) {
                    it.copy(output = result.reason, status = ToolStatus.DENIED, durationMs = duration)
                }
            }
            if (result !is ToolResult.Progress) {
                store.runsById.values
                    .filter { it.phase == RunPhase.RUNNING && it.activeToolName != null }
                    .forEach { run ->
                        val message = store.messagesById[run.messageId]
                        val stillRunning = message?.toolCalls?.any { id ->
                            store.toolCallsById[id]?.status == ToolStatus.RUNNING
                        } == true
                        if (!stillRunning) store.runsById[run.runId] = run.copy(activeToolName = null)
                    }
            }
        }
    }

    private suspend fun onApprovalAsked(runId: String, sessionId: String, approvalId: String, toolName: String) {
        val request = withContext(Dispatchers.IO) {
            runCatching { holder?.assembled?.approvalService?.request(approvalId) }.getOrNull()
        }
        onMain {
            val approval = UiApproval(
                id = approvalId,
                runId = request?.runId?.ifBlank { runId } ?: runId,
                toolName = request?.toolName ?: toolName,
                prompt = request?.prompt ?: toolName,
                sessionId = sessionId,
            )
            if (store.approvals.none { it.id == approvalId }) store.approvals.add(approval)
            store.runsById[runId]?.let { store.runsById[runId] = it.copy(phase = RunPhase.AWAITING_APPROVAL) }
        }
    }

    private suspend fun pollApprovals() {
        val service = runCatching { holder?.assembled?.approvalService }.getOrNull() ?: return
        val pending: List<ApprovalRequest> = runCatching { service.pendingRequests() }.getOrNull() ?: return
        onMain {
            store.retainApprovals(pending.map { it.id }.toSet())
            pending.forEach { request ->
                if (store.approvals.none { it.id == request.id }) {
                    store.approvals.add(
                        UiApproval(
                            id = request.id,
                            runId = request.runId,
                            toolName = request.toolName,
                            prompt = request.prompt,
                            sessionId = SessionScopeIds.of(request.session),
                        )
                    )
                }
            }
            if (pending.isEmpty()) {
                store.runsById.values
                    .filter { it.phase == RunPhase.AWAITING_APPROVAL }
                    .forEach { run -> store.runsById[run.runId] = run.copy(phase = RunPhase.RUNNING) }
            }
        }
    }

    fun decideApproval(approval: UiApproval, result: ApprovalResult) {
        viewModelScope.launch(Dispatchers.IO) {
            val activeHolder = holder ?: return@launch
            val applied = runCatching {
                activeHolder.assembled.approvalService.complete(approval.id, result)
            }.getOrDefault(false)
            if (applied && approval.runId.isNotBlank()) activeHolder.resumeRun(approval.runId)
            onMain {
                store.removeApproval(approval.id)
                store.runsById[approval.runId]?.let { run ->
                    store.runsById[approval.runId] = run.copy(
                        phase = if (result.isApproved) RunPhase.RUNNING else RunPhase.CANCELLED,
                    )
                }
                store.snackbarMessage.value = when {
                    !applied -> "Approval already resolved"
                    result.isApproved -> "Approved ${approval.toolName}"
                    else -> "Denied ${approval.toolName}"
                }
            }
        }
    }

    private suspend fun onRunResult(
        runId: String,
        messageId: String,
        sessionId: String,
        session: SessionKey,
        userText: String,
        result: RunResult,
    ) {
        val buffered = buffers.remove(messageId)?.let { buffer -> synchronized(buffer) { buffer.toString() } }
        onMain {
            store.streamingText.remove(messageId)
            when (result) {
                is RunResult.Completed -> {
                    store.updateMessage(messageId) { message ->
                        val text = buffered?.takeIf { it.isNotBlank() }
                            ?: message.text.ifBlank { result.finalText }
                        message.copy(text = text, streaming = false)
                    }
                    store.runsById[runId]?.let {
                        store.runsById[runId] = it.copy(phase = RunPhase.COMPLETED, activeToolName = null)
                    }
                    store.memoryUpdatedAt.value = System.currentTimeMillis()
                }
                is RunResult.Cancelled -> {
                    store.updateMessage(messageId) { message ->
                        val text = buffered?.takeIf { it.isNotBlank() } ?: message.text
                        message.copy(
                            text = if (text.isBlank()) "Cancelled: ${result.reason}" else text,
                            streaming = false,
                        )
                    }
                    store.runsById[runId]?.let {
                        store.runsById[runId] = it.copy(phase = RunPhase.CANCELLED, activeToolName = null)
                    }
                }
                is RunResult.Failed -> {
                    val error = result.error.message ?: result.error.javaClass.simpleName
                    store.updateMessage(messageId) { message ->
                        val text = buffered?.takeIf { it.isNotBlank() } ?: message.text
                        message.copy(
                            text = if (text.isBlank()) "Failed: $error" else "$text\n\nFailed: $error",
                            streaming = false,
                        )
                    }
                    store.runsById[runId]?.let {
                        store.runsById[runId] =
                            it.copy(phase = RunPhase.FAILED, activeToolName = null, errorText = error)
                    }
                }
                is RunResult.RequiresApproval -> {
                    store.updateMessage(messageId) { message ->
                        val text = buffered?.takeIf { it.isNotBlank() } ?: message.text
                        message.copy(text = text, streaming = false)
                    }
                    store.runsById[runId]?.let {
                        store.runsById[runId] = it.copy(phase = RunPhase.AWAITING_APPROVAL)
                    }
                    val approval = result.approval
                    if (store.approvals.none { it.id == approval.id }) {
                        store.approvals.add(
                            UiApproval(
                                id = approval.id,
                                runId = approval.runId,
                                toolName = approval.toolName,
                                prompt = approval.prompt,
                                sessionId = sessionId,
                            )
                        )
                    }
                }
            }
        }
        if (result is RunResult.Completed) {
            viewModelScope.launch(Dispatchers.IO) {
                val injected = resolveInjectedMemories(sessionId, userText)
                onMain {
                    if (injected.isNotEmpty()) {
                        store.updateMessage(messageId) { it.copy(memoryInjectedIds = injected) }
                    }
                }
                refreshMemoriesFor(session)
            }
        }
    }

    private fun resolveInjectedMemories(sessionId: String, userText: String): List<String> {
        val dao = holder?.memoryDao ?: return emptyList()
        val ranked = runCatching { dao.ftsSearch(listOf(sessionId), userText) }.getOrNull().orEmpty()
        if (ranked.isNotEmpty()) {
            return ranked.entries
                .sortedByDescending { it.value }
                .map { it.key }
                .take(MEMORY_INJECTION_LIMIT)
        }
        val active = runCatching { dao.memoriesInScope(sessionId, false) }
            .getOrNull()
            .orEmpty()
            .filter { it.status == MemoryStatus.ACTIVE }
            .sortedByDescending { it.updatedAt }
            .take(MEMORY_INJECTION_LIMIT)
        return active.map { it.memoryId }
    }

    fun clearBudgetWarning() {
        store.budgetWarning.value = null
    }

    fun cancelActiveRun(sessionId: String) {
        val runs = store.activeRuns(sessionId)
        if (runs.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val activeHolder = holder ?: return@launch
            runs.forEach { run -> runCatching { activeHolder.runtime.cancel(run.runId) } }
        }
    }

    fun activeRunFor(sessionId: String): UiRun? =
        store.runsById.values.firstOrNull {
            it.sessionId == sessionId &&
                (it.phase == RunPhase.RUNNING || it.phase == RunPhase.AWAITING_APPROVAL)
        }

    fun refreshMemories() {
        val sessionId = store.activeSessionId.value
        val session = store.sessionsById[sessionId]?.session ?: return
        viewModelScope.launch(Dispatchers.IO) { refreshMemoriesFor(session) }
    }

    private suspend fun refreshMemoriesFor(session: SessionKey) {
        val dao = holder?.memoryDao ?: return
        val scopeId = SessionScopeIds.of(session)
        val records = runCatching { dao.memoriesInScope(scopeId, true) }.getOrNull() ?: return
        val mapped = records
            .filter { it.status != MemoryStatus.DELETED }
            .sortedByDescending { it.updatedAt }
            .map { record ->
                UiMemory(
                    id = record.memoryId,
                    title = record.title,
                    content = record.content,
                    category = record.category.name,
                    sourceType = record.sourceType.name,
                    status = record.status.name,
                    importance = record.importance,
                    confidence = record.confidence,
                    updatedAt = record.updatedAt,
                )
            }
        onMain {
            store.memories.clear()
            store.memories.addAll(mapped)
        }
    }

    fun forgetMemory(memoryId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val dao = holder?.memoryDao
            val record = runCatching { dao?.getMemory(memoryId) }.getOrNull()
            if (dao == null || record == null) {
                onMain { store.memoryStatus.value = "Memory not found" }
                return@launch
            }
            val updated = record.copy(
                status = MemoryStatus.DELETED,
                version = record.version + 1,
                updatedAt = System.currentTimeMillis(),
            )
            val ok = runCatching { dao.updateMemory(updated) }.getOrDefault(false)
            onMain {
                store.memoryStatus.value = if (ok) "Memory forgotten" else "Forget failed"
                if (ok) {
                    store.removeMemory(memoryId)
                    store.highlightedMemoryIds.remove(memoryId)
                }
            }
        }
    }

    fun updateMemory(memoryId: String, title: String, content: String, category: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val dao = holder?.memoryDao
            val record = runCatching { dao?.getMemory(memoryId) }.getOrNull()
            if (dao == null || record == null) {
                onMain { store.memoryStatus.value = "Memory not found" }
                return@launch
            }
            val resolvedCategory = runCatching { MemoryCategory.valueOf(category) }
                .getOrDefault(record.category)
            val updated = record.copy(
                title = title.trim(),
                content = content.trim(),
                category = resolvedCategory,
                version = record.version + 1,
                updatedAt = System.currentTimeMillis(),
            )
            val ok = runCatching { dao.updateMemory(updated) }.getOrDefault(false)
            onMain {
                store.memoryStatus.value = if (ok) "Memory updated" else "Update failed"
                val index = store.memories.indexOfFirst { it.id == memoryId }
                if (ok && index >= 0) {
                    store.memories[index] = store.memories[index].copy(
                        title = updated.title,
                        content = updated.content,
                        category = updated.category.name,
                        updatedAt = updated.updatedAt,
                    )
                }
            }
        }
    }

    fun openInspector(tab: InspectorTab, toolCallId: String? = null, memoryIds: List<String> = emptyList()) {
        store.inspectorTab.value = tab
        store.inspectorOpen.value = true
        store.focusedToolCallId.value = toolCallId
        if (memoryIds.isNotEmpty()) {
            store.highlightedMemoryIds.clear()
            store.highlightedMemoryIds.addAll(memoryIds)
        }
        if (tab == InspectorTab.MEMORY) refreshMemories()
        if (store.mobileScreen.value == MobileScreen.CHAT) store.mobileScreen.value = MobileScreen.INSPECTOR
    }

    fun closeInspector() {
        store.inspectorOpen.value = false
        store.focusedToolCallId.value = null
        if (store.mobileScreen.value == MobileScreen.INSPECTOR) store.mobileScreen.value = MobileScreen.CHAT
    }

    fun toggleTheme() {
        store.themeMode.value = when (store.themeMode.value) {
            ThemeMode.DARK -> ThemeMode.LIGHT
            ThemeMode.LIGHT -> ThemeMode.SYSTEM
            ThemeMode.SYSTEM -> ThemeMode.DARK
        }
    }

    fun loadModelSettings(): ModelSettings = holder?.settings?.loadModel() ?: ModelSettings()

    fun saveModelSettings(settings: ModelSettings) {
        val currentHolder = holder
        currentHolder?.settings?.saveModel(settings)
        currentHolder?.refreshConfiguredModel()
        val resolved = runCatching { currentHolder?.settings?.toResolvedConfig(settings)?.modelName }.getOrNull()
        configuredModelName.value = resolved
        store.configuredModel.value = resolved
        store.snackbarMessage.value = "Saved"
    }

    fun startHarnessService() {
        runCatching {
            val intent = Intent(app, HarnessService::class.java)
            app.startForegroundService(intent)
        }.onSuccess {
            store.serviceStatus.value = "Harness foreground service started"
        }.onFailure { error ->
            store.serviceStatus.value = "Start failed: ${error.message ?: error.javaClass.simpleName}"
        }
    }

    fun requestShizukuPermission() {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            store.shizukuStatus.value = SHIZUKU_UNAVAILABLE
            return
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) {
            store.shizukuStatus.value = SHIZUKU_GRANTED
            return
        }
        runCatching { Shizuku.requestPermission(SHIZUKU_REQUEST_CODE) }.onFailure { error ->
            store.shizukuStatus.value = "Request failed: ${error.message ?: error.javaClass.simpleName}"
        }
    }

    fun shellTierSummary(): String {
        val tiers: Set<PrivilegeTier> = runCatching { holder?.availableShellTiers }.getOrNull() ?: emptySet()
        return tiers.map { it.name }.sorted().joinToString(", ")
    }

    fun runSlashCommand(command: String) {
        val sessionId = store.activeSessionId.value
        val session = store.sessionsById[sessionId]?.session ?: return
        when (command) {
            "/clear" -> {
                store.clearMessages(sessionId)
                store.snackbarMessage.value = "Cleared local transcript"
            }
            "/compact" -> {
                store.snackbarMessage.value = "Compacting…"
                viewModelScope.launch(Dispatchers.IO) {
                    val adapter = holder?.memoryAdapter
                    val outcome = runCatching { adapter?.compact(session) }.getOrNull()
                    onMain {
                        store.snackbarMessage.value = when {
                            outcome == null -> "Memory engine unavailable"
                            outcome.compacted -> "Compacted ${outcome.usageBefore} → ${outcome.usageAfter}"
                            else -> "Nothing to compact"
                        }
                    }
                }
            }
            "/model" -> store.settingsOpen.value = true
            "/market" -> {
                val intent = Intent(app, PluginMarketActivity::class.java)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { app.startActivity(intent) }
            }
            "/approvals" -> {
                val intent = Intent(app, ApprovalActivity::class.java)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { app.startActivity(intent) }
            }
            else -> store.snackbarMessage.value = "Unknown command $command"
        }
    }

    fun toolNames(): List<String> =
        runCatching { holder?.toolRegistry?.list()?.map { it.name } }.getOrNull().orEmpty()

    fun addAttachment(uri: Uri) {
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "attachment"
        val size = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        }.getOrNull()
        store.attachments.add(
            UiAttachment(
                id = UUID.randomUUID().toString(),
                name = name,
                uri = uri.toString(),
                mimeType = runCatching { app.contentResolver.getType(uri) }.getOrNull(),
                sizeBytes = size,
            )
        )
    }

    fun removeAttachment(id: String) {
        store.removeAttachment(id)
    }

    fun consumeSnackbar() {
        store.snackbarMessage.value = null
    }

    fun displayRows(sessionId: String): List<ChatDisplayRow> {
        val messages = store.messageIds(sessionId).mapNotNull { store.messagesById[it] }
        if (messages.isEmpty()) return emptyList()
        val rows = ArrayList<ChatDisplayRow>(messages.size)
        var previous: UiMessage? = null
        var previousDay: Long? = null
        messages.forEach { message ->
            val prev = previous
            val grouped = prev != null &&
                prev.role == message.role &&
                message.timestamp - prev.timestamp <= DISPLAY_GROUP_WINDOW_MS
            if (grouped && rows.isNotEmpty()) {
                val lastIndex = rows.size - 1
                rows[lastIndex] = rows[lastIndex].copy(isLastInGroup = false)
            }
            val day = dayKeyOf(message.timestamp)
            val dayChanged = previousDay == null || previousDay != day
            rows.add(
                ChatDisplayRow(
                    message = message,
                    isFirstInGroup = !grouped,
                    isLastInGroup = true,
                    showDateHeader = dayChanged,
                )
            )
            previous = message
            previousDay = day
        }
        return rows
    }

    private fun dayKeyOf(timestamp: Long): Long {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = timestamp
        return calendar.get(Calendar.YEAR).toLong() * 1000L + calendar.get(Calendar.DAY_OF_YEAR)
    }

    override fun onCleared() {
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
        super.onCleared()
    }

    private suspend fun onMain(block: () -> Unit) {
        withContext(Dispatchers.Main.immediate) { block() }
    }

    private companion object {
        const val SESSION_PLATFORM = "local"
        const val SESSION_BOT_ACCOUNT_ID = "local-bot"
        const val SESSION_CHAT_ID = "local-chat"
        const val SESSION_USER_ID = "local-user"
        const val SESSION_USER_NAME = "本地用户"
        const val APPROVAL_POLL_INTERVAL_MS = 1000L
        const val OBSERVE_DRAIN_MS = 150L
        const val HISTORY_LIMIT = 200
        const val MEMORY_INJECTION_LIMIT = 6
        const val SHIZUKU_REQUEST_CODE = 4242
        const val SHIZUKU_UNAVAILABLE = "Shizuku unavailable"
        const val SHIZUKU_GRANTED = "Shizuku permission granted"
        const val SHIZUKU_DENIED = "Shizuku permission denied"
        const val CANCELLED_REASON = "cancelled"
        const val DISPLAY_GROUP_WINDOW_MS = 120_000L
        const val DEFAULT_HTTP_PORT = 80
        const val EVENT_STREAM_CONNECT_TIMEOUT_MS = 5_000
        const val EVENT_STREAM_READ_TIMEOUT_MS = 120_000
        const val SSE_ID_PREFIX = "id:"
        const val SSE_DATA_PREFIX = "data:"
        const val BUDGET_WARNING_PERCENT = 80
    }
}
