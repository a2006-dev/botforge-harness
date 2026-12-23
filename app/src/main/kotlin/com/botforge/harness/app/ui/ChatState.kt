package com.botforge.harness.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import com.botforge.harness.core.SessionKey

enum class UiRole { USER, ASSISTANT, SYSTEM }

enum class ToolStatus { RUNNING, SUCCESS, FAILURE, DENIED }

enum class RunPhase { RUNNING, AWAITING_APPROVAL, COMPLETED, CANCELLED, FAILED }

enum class SessionKind { AGENT, TASK }

enum class InspectorTab { TOOL_TRACE, MEMORY, ARTIFACTS }

enum class ThemeMode { DARK, LIGHT, SYSTEM }

enum class MobileScreen { LIST, CHAT, INSPECTOR }

sealed interface ConnectionStatus {
    data object OfflineUnconfigured : ConnectionStatus
    data class Ready(val modelName: String) : ConnectionStatus
    data object Thinking : ConnectionStatus
    data class RunningTool(val name: String, val detail: String) : ConnectionStatus
    data object AwaitingApproval : ConnectionStatus
    data class Error(val message: String) : ConnectionStatus
    data object MemoryUpdated : ConnectionStatus
}

@Immutable
data class UiToolCall(
    val callId: String,
    val name: String,
    val inputSummary: String,
    val output: String,
    val status: ToolStatus,
    val startedAt: Long,
    val durationMs: Long?,
    val readOnly: Boolean,
)

@Immutable
data class UiMessage(
    val id: String,
    val sessionId: String,
    val role: UiRole,
    val text: String,
    val timestamp: Long,
    val toolCalls: List<String> = emptyList(),
    val streaming: Boolean = false,
    val memoryInjectedIds: List<String> = emptyList(),
    val runId: String? = null,
)

@Immutable
data class UiRun(
    val runId: String,
    val sessionId: String,
    val messageId: String,
    val phase: RunPhase,
    val activeToolName: String? = null,
    val toolIndex: Int = 0,
    val toolTotal: Int = 0,
    val startedAt: Long = System.currentTimeMillis(),
    val errorText: String? = null,
)

@Immutable
data class UiSession(
    val id: String,
    val session: SessionKey,
    val title: String,
    val preview: String = "",
    val lastTimestamp: Long = 0L,
    val unread: Int = 0,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val archived: Boolean = false,
    val kind: SessionKind = SessionKind.AGENT,
)

@Immutable
data class UiApproval(
    val id: String,
    val runId: String,
    val toolName: String,
    val prompt: String,
    val sessionId: String,
)

@Immutable
data class UiMemory(
    val id: String,
    val title: String,
    val content: String,
    val category: String,
    val sourceType: String,
    val status: String,
    val importance: Double,
    val confidence: Double,
    val updatedAt: Long,
)

@Immutable
data class UiAttachment(
    val id: String,
    val name: String,
    val uri: String,
    val mimeType: String?,
    val sizeBytes: Long?,
)

class ChatStore {

    val sessionsById = mutableStateMapOf<String, UiSession>()

    val sessionOrder = mutableStateListOf<String>()

    val messagesById = mutableStateMapOf<String, UiMessage>()

    val messagesBySession = mutableStateMapOf<String, List<String>>()

    val toolCallsById = mutableStateMapOf<String, UiToolCall>()

    val runsById = mutableStateMapOf<String, UiRun>()

    val streamingText = mutableStateMapOf<String, String>()

    val approvals = mutableStateListOf<UiApproval>()

    val memories = mutableStateListOf<UiMemory>()

    val highlightedMemoryIds = mutableStateListOf<String>()

    val attachments = mutableStateListOf<UiAttachment>()

    val activeSessionId = mutableStateOf("")

    val inspectorOpen = mutableStateOf(false)

    val inspectorTab = mutableStateOf(InspectorTab.TOOL_TRACE)

    val composerText = mutableStateOf("")

    val themeMode = mutableStateOf(ThemeMode.DARK)

    val snackbarMessage = mutableStateOf<String?>(null)

    val shizukuStatus = mutableStateOf("")

    val serviceStatus = mutableStateOf("")

    val memoryStatus = mutableStateOf("")

    val memoryUpdatedAt = mutableStateOf(0L)

    val budgetWarning = mutableStateOf<String?>(null)

    val commandPaletteOpen = mutableStateOf(false)

    val settingsOpen = mutableStateOf(false)

    val mobileScreen = mutableStateOf(MobileScreen.LIST)

    val drawerOpen = mutableStateOf(false)

    val setupBannerDismissed = mutableStateOf(false)

    val configuredModel = mutableStateOf<String?>(null)

    val focusedToolCallId = mutableStateOf<String?>(null)

    val searchQuery = mutableStateOf("")

    val composerFocusTick = mutableStateOf(0)

    fun messageIds(sessionId: String): List<String> = messagesBySession[sessionId] ?: emptyList()

    fun appendMessage(message: UiMessage) {
        messagesById[message.id] = message
        val current = messagesBySession[message.sessionId] ?: emptyList()
        messagesBySession[message.sessionId] = current + message.id
        val session = sessionsById[message.sessionId]
        if (session != null) {
            val bump = message.role == UiRole.ASSISTANT && message.sessionId != activeSessionId.value
            sessionsById[message.sessionId] = session.copy(
                preview = messagePreview(message),
                lastTimestamp = message.timestamp,
                unread = if (bump) session.unread + 1 else session.unread,
            )
        }
    }

    fun clearUnread(sessionId: String) {
        val session = sessionsById[sessionId] ?: return
        if (session.unread > 0) sessionsById[sessionId] = session.copy(unread = 0)
    }

    fun updateMessage(id: String, transform: (UiMessage) -> UiMessage) {
        val existing = messagesById[id] ?: return
        val updated = transform(existing)
        messagesById[id] = updated
        val session = sessionsById[updated.sessionId]
        if (session != null && updated.text.isNotBlank()) {
            sessionsById[updated.sessionId] = session.copy(preview = messagePreview(updated))
        }
    }

    fun appendToolCall(messageId: String, callId: String) {
        updateMessage(messageId) { message ->
            if (message.toolCalls.contains(callId)) message else message.copy(toolCalls = message.toolCalls + callId)
        }
    }

    fun updateToolCall(callId: String, transform: (UiToolCall) -> UiToolCall) {
        val existing = toolCallsById[callId] ?: return
        toolCallsById[callId] = transform(existing)
    }

    fun clearMessages(sessionId: String) {
        val ids = messagesBySession[sessionId] ?: emptyList()
        ids.forEach { id ->
            val message = messagesById[id]
            messagesById.remove(id)
            streamingText.remove(id)
            message?.toolCalls?.forEach { callId -> toolCallsById.remove(callId) }
        }
        messagesBySession[sessionId] = emptyList()
        val session = sessionsById[sessionId]
        if (session != null) sessionsById[sessionId] = session.copy(preview = "")
    }

    fun removeApproval(id: String) {
        val index = approvals.indexOfFirst { it.id == id }
        if (index >= 0) approvals.removeAt(index)
    }

    fun retainApprovals(ids: Set<String>) {
        val stale = approvals.filter { it.id !in ids }.map { it.id }
        stale.forEach { removeApproval(it) }
    }

    fun removeAttachment(id: String) {
        val index = attachments.indexOfFirst { it.id == id }
        if (index >= 0) attachments.removeAt(index)
    }

    fun removeMemory(id: String) {
        val index = memories.indexOfFirst { it.id == id }
        if (index >= 0) memories.removeAt(index)
    }

    fun activeRuns(sessionId: String): List<UiRun> =
        runsById.values.filter { it.sessionId == sessionId && (it.phase == RunPhase.RUNNING || it.phase == RunPhase.AWAITING_APPROVAL) }

    fun messagePreview(message: UiMessage): String {
        val text = message.text.trim().replace('\n', ' ')
        if (text.isNotEmpty()) return text.take(PREVIEW_CHARS)
        if (message.toolCalls.isNotEmpty()) {
            val first = toolCallsById[message.toolCalls.first()]
            if (first != null) return "tool: ${first.name}"
            return "tool call"
        }
        return ""
    }

    private companion object {
        const val PREVIEW_CHARS = 80
    }
}
